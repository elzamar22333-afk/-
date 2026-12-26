package com.math.board

import ai.onnxruntime.*
import android.graphics.*
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer

class Recognizer(private val dir: File) {
    private val base = "https://huggingface.co/HeaPPor/TexTeller_int8/resolve/main/"
    private val names = listOf("tokens.json", "encoder_model.onnx", "decoder_model_merged.onnx")
    fun ready() = names.all { File(dir, it).exists() }

    fun download(progress: (String) -> Unit) {
        for (n in names) {
            val out = File(dir, n)
            if (out.exists()) continue
            val c = URL(base + n).openConnection() as HttpURLConnection
            check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            val total = c.contentLengthLong
            val part = File(dir, "$n.part")
            var done = 0L
            var shown = -1L
            c.inputStream.use { i -> part.outputStream().use { o ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val r = i.read(buf); if (r < 0) break
                    o.write(buf, 0, r); done += r
                    if (done / 5_000_000 != shown) { shown = done / 5_000_000; progress("$n\n${done / 1_000_000} MB") }
                }
            } }
            check(total < 0 || done == total) { "تنزيل ناقص" }
            check(part.renameTo(out))
        }
    }

    // الصورة: 448×448 رمادية، محاذاة أعلى اليسار
    private fun pixels(src: Bitmap): FloatArray {
        val s = 448f / maxOf(src.width, src.height)
        val w = (src.width * s).toInt().coerceIn(1, 448)
        val h = (src.height * s).toInt().coerceIn(1, 448)
        val small = Bitmap.createScaledBitmap(src, w, h, true)
        val out = FloatArray(448 * 448)
        for (y in 0 until h) for (x in 0 until w)
            out[y * 448 + x] = (Color.red(small.getPixel(x, y)) / 255f - 0.9545f) / 0.1539f
        return out
    }

    private fun decode(ids: List<Int>): String {
        val json = JSONTokener(File(dir, "tokens.json").readText()).nextValue()
        fun token(id: Int) = if (json is JSONArray) json.getString(id) else (json as JSONObject).getString("$id")
        // عكس ترميز البايتات المستخدم في GPT-2
        val printable = (33..126) + (161..172) + (174..255)
        val map = HashMap<Char, Int>()
        printable.forEach { map[it.toChar()] = it }
        var n = 0
        for (b in 0..255) if (b !in printable) map[(256 + n++).toChar()] = b
        val bytes = ids.flatMap { id -> token(id).map { (map[it] ?: 32).toByte() } }
        return String(bytes.toByteArray(), Charsets.UTF_8).trim()
    }

    fun recognize(image: Bitmap): String {
        val env = OrtEnvironment.getEnvironment()
        val encoded = env.createSession(File(dir, "encoder_model.onnx").path).use { enc ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(pixels(image)), longArrayOf(1, 1, 448, 448)).use { px ->
                enc.run(mapOf("pixel_values" to px)).use { r ->
                    val t = r[0] as OnnxTensor
                    val buf = t.floatBuffer
                    val copy = FloatBuffer.allocate(buf.remaining()).put(buf)
                    copy.rewind()
                    copy to t.info.shape
                }
            }
        }
        val ids = mutableListOf<Int>()
        env.createSession(File(dir, "decoder_model_merged.onnx").path).use { dec ->
            val hidden = OnnxTensor.createTensor(env, encoded.first, encoded.second)
            var first: OrtSession.Result? = null
            var last: OrtSession.Result? = null
            var token = 0L
            for (step in 0 until 256) {
                val inputs = HashMap<String, OnnxTensor>()
                val temp = mutableListOf<OnnxTensor>()
                for ((name, node) in dec.inputInfo) {
                    inputs[name] = when {
                        name == "input_ids" -> OnnxTensor.createTensor(env, arrayOf(longArrayOf(token))).also { temp.add(it) }
                        name == "encoder_hidden_states" -> hidden
                        name == "use_cache_branch" -> OnnxTensor.createTensor(env, booleanArrayOf(step > 0)).also { temp.add(it) }
                        name.startsWith("past_key_values") -> {
                            val key = name.replace("past_key_values", "present")
                            if (step == 0) {
                                val s = (node.info as TensorInfo).shape
                                val heads = if (s[1] > 0) s[1] else 16L
                                val size = if (s[3] > 0) s[3] else 64L
                                OnnxTensor.createTensor(env, FloatBuffer.allocate(0), longArrayOf(1, heads, 0, size)).also { temp.add(it) }
                            } else {
                                val from = if (".encoder." in name) first!! else last!!
                                from.get(key).get() as OnnxTensor
                            }
                        }
                        else -> error("مدخل غير متوقع: $name")
                    }
                }
                val result = dec.run(inputs)
                temp.forEach { it.close() }
                val logits = result.get("logits").get() as OnnxTensor
                val shape = logits.info.shape
                val vocab = shape[2].toInt()
                val buf = logits.floatBuffer
                val start = (shape[1].toInt() - 1) * vocab
                var best = 0
                for (v in 1 until vocab) if (buf.get(start + v) > buf.get(start + best)) best = v
                if (last != null && last !== first) last?.close()
                if (first == null) first = result
                last = result
                if (best == 2) break
                ids.add(best)
                token = best.toLong()
            }
            if (last !== first) last?.close()
            first?.close()
            hidden.close()
        }
        return decode(ids)
    }
}
