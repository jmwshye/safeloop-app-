package com.safeloop.app

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * 공개 데이터 재생 평가. 데이터는 저장소에 넣지 않는다. 환경 변수 SAFELOOP_UMAFALL에 압축을 푼 폴더를 주면 돌고, 없으면 건너뛴다.
 * 결과는 "공개 데이터(실험실에서 매트 위로 일부러 넘어짐) 기준"이며 현장 성능이 아니다.
 *
 * UMAFall(말라가 대학, CC BY 4.0): 오른쪽 바지 주머니 폰(가속도 약 200Hz)과 몸에 단 센서 4개(허리·가슴·손목·발목, 가속도 약 20Hz)를
 * 같은 시도에서 동시에 기록했다. 그래서 같은 넘어짐 하나로 "폰만 / 몸 센서만 / 둘 다"를 공정하게 비교할 수 있다.
 * 몸 센서는 20Hz라 짧은 충격의 꼭짓점이 낮게 잡힌다. 그래서 폰도 20Hz로 낮춘 결과를 함께 내서 센서 위치 차이와 측정 간격 차이를 나눠 본다.
 */
class PublicDatasetEval {
    /** 시도 하나. streams: 센서 번호 → (시각 ms, x, y, z[G]) */
    class Trial(val subject: Int, val fall: Boolean, val activity: String, val streams: Map<Int, List<DoubleArray>>)

    /** 입력 하나: 어느 센서를 몇 Hz로 넣는지 */
    class Track(val name: String, val sensor: Int, val hz: Int)

    companion object {
        const val PHONE = 0
        const val CHEST = 1
        const val WAIST = 2
        val TRACKS = listOf(
            Track("폰(주머니) 50Hz · 앱과 같은 간격", PHONE, 50),
            Track("폰(주머니) 20Hz · 몸 센서와 같은 간격", PHONE, 20),
            Track("몸 센서(허리) 20Hz", WAIST, 20),
            Track("몸 센서(가슴) 20Hz", CHEST, 20),
        )

        fun readUmaFall(file: File): Trial? {
            val m = Regex("""UMAFall_Subject_(\d+)_(ADL|Fall)_(.+?)_\d+_""").find(file.name) ?: return null
            val streams = HashMap<Int, MutableList<DoubleArray>>()
            file.forEachLine { line ->
                if (line.isEmpty() || !line[0].isDigit()) return@forEachLine
                val p = line.split(';')
                // 시각; 번호; X; Y; Z; 종류(0=가속도); 센서 번호
                if (p.size < 7 || p[5].trim() != "0") return@forEachLine
                val id = p[6].trim().toIntOrNull() ?: return@forEachLine
                val v = doubleArrayOf(p[0].trim().toDoubleOrNull() ?: Double.NaN, p[2].trim().toDoubleOrNull() ?: Double.NaN,
                    p[3].trim().toDoubleOrNull() ?: Double.NaN, p[4].trim().toDoubleOrNull() ?: Double.NaN)
                if (v.all { it.isFinite() }) streams.getOrPut(id) { mutableListOf() } += v
            }
            return Trial(m.groupValues[1].toInt(), m.groupValues[2] == "Fall", m.groupValues[3], streams)
        }

        /**
         * 중력 포함 가속도(G)를 앱의 감지기에 넣는다. 앱이 원시 가속도만 있을 때 쓰는 방식 그대로 중력을 뺀다(0.8·0.2 저역 통과).
         * hz 간격으로 솎아 내고, 시각이 같거나 거꾸로 간 값은 버린다.
         */
        fun detect(samples: List<DoubleArray>, hz: Int, detector: MotionDetector = MotionDetector()): Boolean {
            val step = 1000.0 / hz
            var next = Double.NEGATIVE_INFINITY
            var gravity: DoubleArray? = null
            for (s in samples) {
                if (s[0] < next) continue
                next = s[0] + step * 0.9
                val v = DoubleArray(3) { s[it + 1] * 9.80665 }
                val g = gravity?.also { for (i in 0..2) it[i] = 0.8 * it[i] + 0.2 * v[i] } ?: v.copyOf().also { gravity = it }
                if (detector.sample(s[0].toLong() + 1_000_000, v[0] - g[0], v[1] - g[1], v[2] - g[2])) return true
            }
            return false
        }

        /** 감지기와 같은 방식으로 만든 (시각 ms, 중력 뺀 크기 m/s²) */
        fun linear(samples: List<DoubleArray>, hz: Int): List<Pair<Double, Double>> {
            val step = 1000.0 / hz
            var next = Double.NEGATIVE_INFINITY
            var gravity: DoubleArray? = null
            val out = ArrayList<Pair<Double, Double>>()
            for (s in samples) {
                if (s[0] < next) continue
                next = s[0] + step * 0.9
                val v = DoubleArray(3) { s[it + 1] * 9.80665 }
                val g = gravity?.also { for (i in 0..2) it[i] = 0.8 * it[i] + 0.2 * v[i] } ?: v.copyOf().also { gravity = it }
                out += s[0] to Math.sqrt((0..2).sumOf { (v[it] - g[it]).let { d -> d * d } })
            }
            return out
        }

        /** 가장 큰 충격(G)과, 그 뒤 3초 중 정지(<1.5m/s²) 비율 */
        fun peakAndStill(lin: List<Pair<Double, Double>>): Pair<Double, Double> {
            val i = lin.indices.maxByOrNull { lin[it].second } ?: return 0.0 to 0.0
            val t0 = lin[i].first
            val after = lin.filter { it.first > t0 && it.first <= t0 + 3000 }
            val still = if (after.isEmpty()) 0.0 else after.count { it.second < 1.5 }.toDouble() / after.size
            return lin[i].second / 9.80665 to still
        }

        /** 충격 후보 하나: 충격 크기(중력 포함 G), 충격 전·후 폰 방향이 바뀐 각도, 충격 뒤 3초 정지 비율 */
        class Cand(val peakG: Double, val angle: Double, val still: Double)

        /**
         * 중력 포함 크기가 minG를 넘을 때마다(1초에 한 번까지) 후보를 만든다. 모두 충격 뒤 3초 안에 알 수 있는 값이라 지금 감지보다 늦어지지 않는다.
         * 방향: 충격 1.5~0.5초 전 평균과 1~2.5초 뒤 평균 사이 각도. 서 있다가 누우면 주머니 폰은 약 90도 돈다.
         */
        fun candidates(samples: List<DoubleArray>, hz: Int, minG: Double = 1.6): List<Cand> {
            val step = 1000.0 / hz
            var next = Double.NEGATIVE_INFINITY
            var gravity: DoubleArray? = null
            val ts = ArrayList<Double>(); val raw = ArrayList<DoubleArray>(); val lin = ArrayList<Double>()
            for (s in samples) {
                if (s[0] < next) continue
                next = s[0] + step * 0.9
                val v = doubleArrayOf(s[1], s[2], s[3])
                val g = gravity?.also { for (i in 0..2) it[i] = 0.8 * it[i] + 0.2 * v[i] } ?: v.copyOf().also { gravity = it }
                ts += s[0]; raw += v; lin += norm(DoubleArray(3) { v[it] - g[it] })
            }
            val out = ArrayList<Cand>()
            var last = Double.NEGATIVE_INFINITY
            for (i in ts.indices) {
                if (norm(raw[i]) < minG || ts[i] < last + 1000) continue
                val t = ts[i]; last = t
                fun range(a: Int, b: Int) = ts.indices.filter { ts[it] > t + a && ts[it] <= t + b }
                val peak = range(-1, 500).maxOf { norm(raw[it]) }
                fun mean(ix: List<Int>) = if (ix.isEmpty()) null else DoubleArray(3) { k -> ix.sumOf { raw[it][k] } / ix.size }
                val before = mean(range(-1500, -500)); val after = mean(range(1000, 2500))
                val angle = if (before == null || after == null) 0.0 else
                    Math.toDegrees(Math.acos(((0..2).sumOf { before[it] * after[it] } / (norm(before) * norm(after))).coerceIn(-1.0, 1.0)))
                val win = range(0, 3000)
                val still = if (win.isEmpty()) 0.0 else win.count { lin[it] < 1.5 / 9.80665 }.toDouble() / win.size
                out += Cand(peak, angle, still)
            }
            return out
        }

        fun norm(v: DoubleArray) = Math.sqrt(v.sumOf { it * it })

        data class Rule(val g: Double, val angle: Double, val still: Double) {
            fun hit(c: Cand) = c.peakG >= g && c.angle >= angle && c.still >= still
            override fun toString() = "충격 %.1fG·방향 %.0f도·정지 %.0f%%".format(Locale.ROOT, g, angle, still * 100)
        }

        val GRID = buildList {
            for (g in listOf(1.6, 1.8, 2.0, 2.2, 2.5, 2.8, 3.0, 3.5)) for (a in listOf(0.0, 20.0, 30.0, 45.0, 60.0))
                for (s in listOf(0.0, 0.3, 0.5, 0.7)) add(Rule(g, a, s))
        }

        /** 일상 동작 오탐 비율이 maxFp 이하인 규칙 중 넘어짐을 가장 많이 잡는 것 */
        fun choose(data: List<Pair<Trial, List<Cand>>>, maxFp: Double): Rule? {
            val adl = data.filter { !it.first.fall }; val fall = data.filter { it.first.fall }
            return GRID.filter { r -> adl.count { (_, c) -> c.any(r::hit) } <= maxFp * adl.size }
                .maxWithOrNull(compareBy<Rule> { r -> fall.count { (_, c) -> c.any(r::hit) } }.thenBy { r -> -adl.count { (_, c) -> c.any(r::hit) } })
        }

        fun median(v: List<Double>) = v.sorted().let { if (it.isEmpty()) Double.NaN else it[it.size / 2] }

        fun pct(n: Int, d: Int) = if (d == 0) "-" else "%.1f%%".format(Locale.ROOT, 100.0 * n / d)
    }

    @Test fun umaFall() {
        val dir = System.getenv("SAFELOOP_UMAFALL")?.let(::File)
        assumeTrue("SAFELOOP_UMAFALL 폴더가 없어 공개 데이터 평가를 건너뜀", dir != null && dir.isDirectory)
        val trials = dir!!.listFiles { f -> f.name.endsWith(".csv") }.orEmpty().sortedBy { it.name }.mapNotNull(::readUmaFall)
        val out = StringBuilder()
        out.appendLine("# UMAFall 재생 평가 (공개 데이터 기준, 현장 성능 아님)")
        out.appendLine()
        out.appendLine("시도 ${trials.size}개 · 참가자 ${trials.map { it.subject }.toSet().size}명 · 넘어짐 ${trials.count { it.fall }} · 일상 동작 ${trials.count { !it.fall }}")
        out.appendLine("감지 규칙: 앱 기본값(충격 3G, 3초 중 70% 정지). 같은 시도에 모든 입력이 있는 경우만 셈.")
        out.appendLine()

        val complete = trials.filter { t -> listOf(PHONE, WAIST, CHEST).all { (t.streams[it]?.size ?: 0) > 50 } }
        val results = TRACKS.associateWith { track -> complete.associateWith { detect(it.streams.getValue(track.sensor), track.hz) } }
        fun line(name: String, extra: String? = null, hit: (Trial) -> Boolean) {
            val falls = complete.filter { it.fall }; val adls = complete.filter { !it.fall }
            val caught = falls.count(hit); val false_ = adls.count(hit)
            out.appendLine("| $name | $caught/${falls.size} (${pct(caught, falls.size)}) | $false_/${adls.size} (${pct(false_, adls.size)}) |" + (extra?.let { " $it |" } ?: ""))
        }
        out.appendLine("## 1. 입력별 결과 (모든 입력이 있는 시도 ${complete.size}개)")
        out.appendLine()
        out.appendLine("| 입력 | 넘어짐 감지 | 일상 동작 오탐 |")
        out.appendLine("| --- | --- | --- |")
        TRACKS.forEach { tr -> line(tr.name) { results.getValue(tr).getValue(it) } }
        val phone = TRACKS[0]; val waist = TRACKS[2]
        line("혼재: 폰 50Hz 또는 허리") { results.getValue(phone).getValue(it) || results.getValue(waist).getValue(it) }
        line("혼재: 폰 50Hz 그리고 허리") { results.getValue(phone).getValue(it) && results.getValue(waist).getValue(it) }
        out.appendLine()

        out.appendLine("## 1-1. 어느 단계에서 놓치는지 (넘어짐 ${complete.count { it.fall }}개)")
        out.appendLine()
        out.appendLine("| 입력 | 충격 3G 이상 | 충격 2G 이상 | 충격 중앙값 | 3G 넘은 것 중 3초 정지 70% 이상 | 그 정지 비율 중앙값 |")
        out.appendLine("| --- | --- | --- | --- | --- | --- |")
        val falls = complete.filter { it.fall }
        TRACKS.forEach { tr ->
            val ps = falls.map { peakAndStill(linear(it.streams.getValue(tr.sensor), tr.hz)) }
            val over = ps.filter { it.first >= 3.0 }
            out.appendLine("| ${tr.name} | ${over.size}/${ps.size} | ${ps.count { it.first >= 2.0 }}/${ps.size} | %.2fG | ${over.count { it.second >= 0.7 }}/${over.size} | %.0f%% |"
                .format(Locale.ROOT, median(ps.map { it.first }), 100 * median(over.map { it.second })))
        }
        out.appendLine()

        out.appendLine("## 2. 동작별 (폰 50Hz)")
        out.appendLine()
        out.appendLine("| 동작 | 구분 | 감지/전체 |")
        out.appendLine("| --- | --- | --- |")
        complete.groupBy { it.activity to it.fall }.toSortedMap(compareBy({ !it.second }, { it.first })).forEach { (k, list) ->
            val n = list.count { results.getValue(phone).getValue(it) }
            out.appendLine("| ${k.first} | ${if (k.second) "넘어짐" else "일상"} | $n/${list.size} |")
        }
        out.appendLine()

        out.appendLine("## 3. 충격 기준을 바꾸면 (폰 50Hz, 정지 70%)")
        out.appendLine()
        out.appendLine("| 충격 기준 | 넘어짐 감지 | 일상 동작 오탐 |")
        out.appendLine("| --- | --- | --- |")
        for (g in listOf(2.0, 2.5, 3.0, 3.5, 4.0)) {
            line("%.1fG".format(Locale.ROOT, g)) { detect(it.streams.getValue(PHONE), 50, MotionDetector(impactG = g)) }
        }
        out.appendLine()
        out.appendLine("## 4. 정지 비율을 바꾸면 (폰 50Hz, 충격 3G)")
        out.appendLine()
        out.appendLine("| 정지 비율 | 넘어짐 감지 | 일상 동작 오탐 |")
        out.appendLine("| --- | --- | --- |")
        for (r in listOf(0.5, 0.6, 0.7, 0.8)) {
            line("%.0f%%".format(Locale.ROOT, r * 100)) { detect(it.streams.getValue(PHONE), 50, MotionDetector(stillRatio = r)) }
        }

        out.appendLine()
        out.appendLine("## 5. 새 규칙: 충격 + 자세 변화 (+정지), 참가자를 나눠 검증")
        out.appendLine()
        out.appendLine("한 사람을 빼고 나머지 18명으로 규칙을 고른 뒤, 뺀 사람에게 적용하는 일을 19번 반복해 합쳤다. 고르는 기준: 일상 동작 오탐 1% 이하에서 넘어짐을 가장 많이 잡기.")
        out.appendLine()
        out.appendLine("| 입력 | 넘어짐 감지 | 일상 동작 오탐 | 자주 고른 규칙 |")
        out.appendLine("| --- | --- | --- | --- |")
        val subjects = complete.map { it.subject }.toSortedSet()
        val perTrack = HashMap<String, Map<Trial, Boolean>>()
        for ((name, sensor, hz) in listOf(Triple("폰 50Hz", PHONE, 50), Triple("허리 20Hz", WAIST, 20), Triple("가슴 20Hz", CHEST, 20))) {
            val data = complete.map { it to candidates(it.streams.getValue(sensor), hz) }
            val chosen = HashMap<Rule, Int>()
            val hits = HashMap<Trial, Boolean>()
            for (s in subjects) {
                val rule = choose(data.filter { it.first.subject != s }, 0.01) ?: Rule(99.0, 0.0, 0.0)
                chosen.merge(rule, 1, Int::plus)
                data.filter { it.first.subject == s }.forEach { (t, c) -> hits[t] = c.any(rule::hit) }
            }
            perTrack[name] = hits
            val top = chosen.entries.sortedByDescending { it.value }.take(2).joinToString(", ") { "${it.key} (${it.value}번)" }
            line("$name · 새 규칙", top, hits::getValue)
        }
        line("혼재: 폰 또는 허리 · 새 규칙", "-") { perTrack.getValue("폰 50Hz").getValue(it) || perTrack.getValue("허리 20Hz").getValue(it) }
        out.appendLine()
        out.appendLine("비교: 지금 앱 규칙(폰 50Hz)은 1장 첫 줄. 위 수치는 규칙을 고를 때 쓰지 않은 사람에게서 나온 값이다.")
        out.appendLine()
        out.appendLine("### 폰 50Hz 새 규칙의 동작별 오탐·감지")
        out.appendLine()
        out.appendLine("| 동작 | 구분 | 감지/전체 |")
        out.appendLine("| --- | --- | --- |")
        val ph = perTrack.getValue("폰 50Hz")
        complete.groupBy { it.activity to it.fall }.toSortedMap(compareBy({ !it.second }, { it.first })).forEach { (k, list) ->
            out.appendLine("| ${k.first} | ${if (k.second) "넘어짐" else "일상"} | ${list.count(ph::getValue)}/${list.size} |")
        }
        out.appendLine()
        val all = complete.map { it to candidates(it.streams.getValue(PHONE), 50) }
        for (fp in listOf(0.0, 0.01, 0.02, 0.05)) {
            val r = choose(all, fp) ?: continue
            out.appendLine("- 전체 19명으로 고르면(오탐 ${(fp * 100).toInt()}% 이하): $r → 넘어짐 ${all.count { it.first.fall && it.second.any(r::hit) }}/${all.count { it.first.fall }}, 오탐 ${all.count { !it.first.fall && it.second.any(r::hit) }}/${all.count { !it.first.fall }}")
        }

        val report = File("build/reports/public-datasets").apply { mkdirs() }.resolve("umafall.md")
        report.writeText(out.toString())
        println(out)
    }
}
