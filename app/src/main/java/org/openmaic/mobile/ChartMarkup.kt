package org.openmaic.mobile

import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal fun chartMarkup(item: JSONObject): String {
    val data = item.optJSONObject("data") ?: return ""
    val labels = data.optJSONArray("labels").strings()
    val legends = data.optJSONArray("legends").strings()
    val values = data.optJSONArray("series") ?: return ""
    val series = (0 until values.length()).mapNotNull { index ->
        values.optJSONArray(index)?.let { row ->
            (0 until minOf(row.length(), 120)).map { i -> row.optDouble(i, 0.0).takeIf(Double::isFinite) ?: 0.0 }
        }
    }.filter { it.isNotEmpty() }.take(12)
    if (series.isEmpty()) return ""
    val colors = item.optJSONArray("themeColors").strings().filter {
        it.matches(Regex("#[0-9a-fA-F]{3,8}"))
    }.ifEmpty { listOf("#7857dc", "#38a6a6", "#e9a748", "#658cd1", "#cc6ca7") }
    fun color(i: Int) = colors[i % colors.size]

    val count = series.maxOf { it.size }
    val min = minOf(0.0, series.minOf { it.min() })
    val max = maxOf(0.0, series.maxOf { it.max() })
    val scale = (max - min).takeIf { it.isFinite() && it > 0.0 } ?: 1.0
    fun cx(i: Int) = 56.0 + (i + .5) * 310.0 / count
    fun cy(n: Double) = 150 - (n - min) / scale * 130
    val type = item.str("chartType", "column")
    val picture = buildString {
        when (type) {
            "pie", "ring" -> {
                val first = series.first().map { it.coerceAtLeast(0.0) }
                val total = first.sum()
                var angle = -PI / 2
                for ((i, value) in first.withIndex()) {
                    if (value == 0.0 || total == 0.0) continue
                    val next = angle + 2 * PI * value / total
                    val x1 = 208 + 67 * cos(angle)
                    val y1 = 87 + 67 * sin(angle)
                    val x2 = 208 + 67 * cos(next)
                    val y2 = 87 + 67 * sin(next)
                    if (value == total) append("<circle cx=\"208\" cy=\"87\" r=\"67\" fill=\"${color(i)}\"/>")
                    else append("<path d=\"M 208 87 L $x1 $y1 A 67 67 0 ${if (next - angle > PI) 1 else 0} 1 $x2 $y2 Z\" fill=\"${color(i)}\"/>")
                    angle = next
                }
                if (type == "ring") append("<circle cx=\"208\" cy=\"87\" r=\"34\" fill=\"#ffffff\"/>")
            }
            "radar" -> {
                fun polar(i: Int, magnitude: Double): Pair<Double, Double> {
                    val angle = -PI / 2 + 2 * PI * i / count
                    return (208 + 64 * magnitude * cos(angle)) to (87 + 64 * magnitude * sin(angle))
                }
                for (grid in listOf(.25, .5, .75, 1.0)) {
                    val points = (0 until count).joinToString(" ") { i -> polar(i, grid).let { (x, y) -> "$x,$y" } }
                    append("<polygon points=\"$points\" fill=\"none\" stroke=\"#d7d9e5\"/>")
                }
                series.forEachIndexed { i, row ->
                    val points = row.mapIndexed { j, value -> polar(j, (value - min) / scale) }
                        .joinToString(" ") { (x, y) -> "$x,$y" }
                    append("<polygon points=\"$points\" fill=\"${color(i)}\" fill-opacity=\".16\" stroke=\"${color(i)}\" stroke-width=\"2\"/>")
                }
            }
            "bar" -> {
                val zero = 55 - min / scale * 305
                append("<path d=\"M $zero 18 V 154\" stroke=\"#c0c3d4\" fill=\"none\"/>")
                series.forEachIndexed { i, row ->
                    val step = 133.0 / count
                    val size = step * .78 / series.size
                    row.forEachIndexed { j, value ->
                        val x = 55 + (value - min) / scale * 305
                        val y = 18 + j * step + i * size
                        append("<rect x=\"${minOf(x, zero)}\" y=\"$y\" width=\"${kotlin.math.abs(x - zero)}\" height=\"$size\" fill=\"${color(i)}\"/>")
                    }
                }
            }
            else -> {
                for (grid in 0..4) {
                    val y = 20 + grid * 32.5
                    append("<path d=\"M 46 $y H 378\" stroke=\"#e2e3ec\" fill=\"none\"/>")
                }
                series.forEachIndexed { i, row ->
                    when (type) {
                        "line", "area", "scatter" -> {
                            val points = row.mapIndexed { j, value -> "${cx(j)},${cy(value)}" }.joinToString(" ")
                            if (type == "area") {
                                val edges = "${cx(0)},${cy(0.0)} $points ${cx(row.lastIndex)},${cy(0.0)}"
                                append("<polygon points=\"$edges\" fill=\"${color(i)}\" fill-opacity=\".18\"/>")
                            }
                            if (type != "scatter") append("<polyline points=\"$points\" fill=\"none\" stroke=\"${color(i)}\" stroke-width=\"2.6\"/>")
                            row.forEachIndexed { j, value ->
                                append("<circle cx=\"${cx(j)}\" cy=\"${cy(value)}\" r=\"2.8\" fill=\"${color(i)}\"/>")
                            }
                        }
                        else -> {
                            val w = 235.0 / count / series.size
                            row.forEachIndexed { j, value ->
                                val y = cy(value)
                                val zero = cy(0.0)
                                val x = cx(j) + (i - series.size / 2.0) * w
                                append("<rect x=\"$x\" y=\"${minOf(y, zero)}\" width=\"${w * .88}\" height=\"${kotlin.math.abs(y - zero)}\" fill=\"${color(i)}\"/>")
                            }
                        }
                    }
                }
                val stride = (count / 10).coerceAtLeast(1)
                labels.take(count).forEachIndexed { i, label ->
                    if (i % stride == 0) append("<text x=\"${cx(i)}\" y=\"171\" text-anchor=\"middle\" font-size=\"11\" fill=\"#353a55\">${escaped(label.take(12))}</text>")
                }
            }
        }
    }
    val keys = if (type in listOf("pie", "ring", "bar", "radar") && legends.isEmpty()) labels else legends
    val legend = keys.take(12).mapIndexed { index, label ->
        "<span style=\"margin:0 .55em;color:${color(index)}\">● ${escaped(label.take(26))}</span>"
    }.joinToString("")
    return "<div style=\"height:100%;display:flex;flex-direction:column;align-items:center;overflow:hidden\"><svg aria-label=\"数据图表\" viewBox=\"0 0 416 176\" style=\"flex:1;min-height:0;width:100%\">$picture</svg><div style=\"font-size:1.4cqw;text-align:center\">$legend</div></div>"
}
