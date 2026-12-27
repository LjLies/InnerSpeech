// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.transcribe

import android.content.Context
import io.github.ljlies.innerspeech.data.Note
import io.github.ljlies.innerspeech.data.Stage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import kotlin.random.Random

/**
 * Two speech models compared on the user's own recordings (docs/design.md, "Comparing speech
 * models"): all of them are transcribed with one, then with the other, and where the texts differ
 * the user listens and picks the better one, not told which model wrote which.
 *
 * An app can't tell a speech app which of its models to use, so the user changes it there between
 * the two runs. The texts the notes already have can be compared with either. Nothing here knows what a model is, only the name the user gave the run. The
 * notes themselves aren't touched. [CompareService] does the transcribing.
 */
object SpeechCompare {
    /** What a model heard in one recording, and how long it took; [error] if it failed. */
    data class Heard(val text: String, val tookMs: Long, val error: String? = null)

    /** One model's run: what the user calls it, and what it heard, by note. */
    data class Run(val name: String, val heard: Map<Long, Heard> = emptyMap()) {
        val ok: Map<Long, Heard> get() = heard.filterValues { it.error == null }
    }

    /** Which text of a [Pair] was picked. */
    enum class Verdict { FIRST, SECOND, NEITHER }

    enum class Source { ORIGINAL, FIRST, SECOND }

    /** Two of the texts of each recording, compared with each other. */
    enum class Pair(val a: Source, val b: Source) {
        MODELS(Source.FIRST, Source.SECOND),
        ORIGINAL_FIRST(Source.ORIGINAL, Source.FIRST),
        ORIGINAL_SECOND(Source.ORIGINAL, Source.SECOND),
    }

    data class State(
        val first: Run? = null,
        val second: Run? = null,
        /**
         * What the notes' own transcripts said when the comparison was made (copied: having a note
         * transcribed again mustn't change what was judged). They come from whatever engine and
         * model was in use when each was recorded, mostly live.
         */
        val original: Run? = null,
        val verdicts: Map<Pair, Map<Long, Verdict>> = emptyMap(),
        /** The language of each recording, as its English name ("Italian"). */
        val languages: Map<Long, String> = emptyMap(),
        /** Decides the order of the recordings, and which text comes first in each. */
        val seed: Long = 0,
    ) {
        fun run(s: Source): Run? = when (s) {
            Source.ORIGINAL -> original
            Source.FIRST -> first
            Source.SECOND -> second
        }

        /** The pairs there are recordings to compare for. */
        val pairs: List<Pair> get() = Pair.entries.filter { Comparison(this, it).both.isNotEmpty() }

        /** The languages of the recordings to compare for [pair], those with the most first. */
        fun languagesOf(pair: Pair): List<String> = Comparison(this, pair).both.mapNotNull { languages[it] }
            .groupingBy { it }.eachCount().entries.sortedWith(compareBy({ -it.value }, { it.key })).map { it.key }
    }

    /**
     * One [pair] of [state]'s texts: where they differ, what was picked, and the results. Only of
     * the recordings in [language] (its English name) if there's one.
     */
    class Comparison(private val state: State, val pair: Pair, val language: String? = null) {
        private val a = state.run(pair.a)
        private val b = state.run(pair.b)
        private val verdicts = state.verdicts[pair].orEmpty()

        /** The recordings that have both texts. */
        val both: Set<Long> = (b?.ok?.keys.orEmpty() intersect a?.ok?.keys.orEmpty())
            .filterTo(mutableSetOf()) { language == null || state.languages[it] == language }

        fun texts(id: Long): kotlin.Pair<String, String> = a!!.heard.getValue(id).text to b!!.heard.getValue(id).text

        /** Those where the words differ (not only capitals or punctuation), in the order to judge them. */
        val different: List<Long> by lazy {
            // Shuffled, so that stopping before the end leaves a fair sample of the notes
            both.filter { id -> texts(id).let { (a, b) -> !sameWords(a, b) } }.sorted().shuffled(Random(state.seed))
        }

        val toJudge: List<Long> get() = different.filter { it !in verdicts }

        /** Whether the pair's second text is shown first for this recording. */
        fun swapped(id: Long): Boolean = Random((state.seed * 31 + id) * 31 + pair.ordinal).nextBoolean()

        /**
         * Every text of the second run is the first's to the letter: most likely the model wasn't
         * changed in between. Not said of a few notes, which could be alike by chance.
         */
        val suspiciouslyAlike: Boolean
            get() = pair == Pair.MODELS && both.size >= ALIKE_FROM && both.all { id -> texts(id).let { (a, b) -> a == b } }

        /** The results: one line for each language, those with the most recordings first. */
        fun scores(): List<Score> = both.groupBy { state.languages[it] }.map { (language, ids) -> score(language, ids) }
            .sortedByDescending { it.total }

        fun total(): Score = score(null, both)

        private fun score(language: String?, ids: Collection<Long>): Score {
            val differ = different.toSet()
            fun count(v: Verdict) = ids.count { it in differ && verdicts[it] == v }
            return Score(
                language, ids.size, ids.count { it !in differ },
                count(Verdict.FIRST), count(Verdict.SECOND), count(Verdict.NEITHER),
            )
        }
    }

    data class Score(
        val language: String?, val total: Int, val alike: Int,
        val first: Int, val second: Int, val neither: Int,
    ) {
        /**
         * Whether one model was picked more often than chance would explain: the sign test, two-sided,
         * at 5%, on the recordings where one was picked.
         */
        val clear: Boolean get() = signTest(first, second) < 0.05

        val judged: Int get() = first + second + neither
    }

    /** How likely a split at least as uneven as [a] to [b] is if both models are as good. */
    fun signTest(a: Int, b: Int): Double {
        val n = a + b
        if (n == 0) return 1.0
        // The sum of n-choose-k over 2^n, by logarithms: n can be hundreds
        var logChoose = 0.0
        var sum = 0.0
        for (k in 0..minOf(a, b)) {
            if (k > 0) logChoose += Math.log((n - k + 1).toDouble()) - Math.log(k.toDouble())
            sum += Math.exp(logChoose - n * Math.log(2.0))
        }
        return minOf(1.0, 2 * sum)
    }

    // The words: letters and digits (with their marks), whatever the script; what's between
    // them (punctuation, spaces) and capitals don't count as differences
    private val WORD = Regex("[\\p{L}\\p{M}\\p{N}]+")

    private fun words(s: String): List<MatchResult> = WORD.findAll(s).toList()

    fun sameWords(a: String, b: String): Boolean =
        words(a).map { it.value.lowercase() } == words(b).map { it.value.lowercase() }

    /**
     * Where the words of [a] and [b] differ, as ranges of each: the words outside their longest
     * common sequence. Empty for texts too long to compare so (they are shown unmarked).
     */
    fun differences(a: String, b: String): kotlin.Pair<List<IntRange>, List<IntRange>> {
        val wa = words(a)
        val wb = words(b)
        val ka = wa.map { it.value.lowercase() }
        val kb = wb.map { it.value.lowercase() }
        var from = 0
        while (from < ka.size && from < kb.size && ka[from] == kb[from]) from++
        var endA = ka.size
        var endB = kb.size
        while (endA > from && endB > from && ka[endA - 1] == kb[endB - 1]) { endA--; endB-- }
        val n = endA - from
        val m = endB - from
        if (n.toLong() * m > MAX_CELLS) return emptyList<IntRange>() to emptyList()
        // common[i][j]: the longest common sequence of what follows word i of a and word j of b
        val common = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            common[i][j] = if (ka[from + i] == kb[from + j]) common[i + 1][j + 1] + 1 else maxOf(common[i + 1][j], common[i][j + 1])
        }
        val onlyA = mutableListOf<IntRange>()
        val onlyB = mutableListOf<IntRange>()
        var i = 0
        var j = 0
        while (i < n || j < m) when {
            i < n && j < m && ka[from + i] == kb[from + j] -> { i++; j++ }
            j == m || (i < n && common[i + 1][j] >= common[i][j + 1]) -> onlyA += wa[from + i++].range
            else -> onlyB += wb[from + j++].range
        }
        return onlyA to onlyB
    }

    fun toJson(s: State): String = JSONObject().apply {
        fun run(r: Run) = JSONObject().put("name", r.name).put("heard", JSONObject().apply {
            for ((id, h) in r.heard) put("$id", JSONObject().put("text", h.text).put("took", h.tookMs).put("error", h.error))
        })
        s.first?.let { put("first", run(it)) }
        s.second?.let { put("second", run(it)) }
        s.original?.let { put("original", run(it)) }
        put("judged", JSONObject().apply {
            for ((pair, verdicts) in s.verdicts) put(pair.name, JSONObject().apply { for ((id, v) in verdicts) put("$id", v.name) })
        })
        put("languages", JSONObject().apply { for ((id, l) in s.languages) put("$id", l) })
        put("seed", s.seed)
    }.toString()

    fun fromJson(text: String): State {
        val o = JSONObject(text)
        fun <T> JSONObject?.byNote(value: JSONObject.(String) -> T): Map<Long, T> =
            this?.let { map -> map.keys().asSequence().associate { it.toLong() to map.value(it) } }.orEmpty()
        fun run(r: JSONObject?) = r?.let {
            Run(it.getString("name"), it.optJSONObject("heard").byNote { id ->
                getJSONObject(id).let { h -> Heard(h.getString("text"), h.getLong("took"), if (h.has("error")) h.getString("error") else null) }
            })
        }
        fun verdicts(v: JSONObject?) = v.byNote { Verdict.valueOf(getString(it)) }
        val judged = o.optJSONObject("judged")
        return State(
            run(o.optJSONObject("first")), run(o.optJSONObject("second")), run(o.optJSONObject("original")),
            // Without "judged" it's from the test build that compared only the two models
            if (judged == null) mapOf(Pair.MODELS to verdicts(o.optJSONObject("verdicts"))).filterValues { it.isNotEmpty() }
            else judged.keys().asSequence().associate { Pair.valueOf(it) to verdicts(judged.optJSONObject(it)) },
            o.optJSONObject("languages").byNote { getString(it) },
            o.optLong("seed"),
        )
    }

    /** [s] without the notes that aren't in [ids]: a deleted note's words mustn't stay here. */
    fun only(s: State, ids: Set<Long>): State {
        fun Run.only() = copy(heard = heard.filterKeys { it in ids })
        return s.copy(
            first = s.first?.only(), second = s.second?.only(), original = s.original?.only(),
            verdicts = s.verdicts.mapValues { (_, v) -> v.filterKeys { it in ids } }, languages = s.languages.filterKeys { it in ids },
        )
    }

    /** [s] with the transcripts of those [notes] in the first run that it hasn't copied yet. */
    fun withOriginals(s: State, notes: List<Note>): State {
        val wanted = s.first?.heard?.keys.orEmpty() - s.original?.heard?.keys.orEmpty()
        val new = notes.filter { it.id in wanted && it.stage != Stage.RECORDING && it.stage != Stage.TRANSCRIBING }
            .associate { it.id to Heard(it.transcript, 0) }
        if (new.isEmpty()) return s
        return s.copy(original = Run("", s.original?.heard.orEmpty() + new))
    }

    // The one comparison there is, kept in a file of the app's until it's started over

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var file: File? = null
    private val saving = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** Reads the comparison kept, if any, leaving out notes deleted since ([ids]: those there are). */
    @Synchronized
    fun init(context: Context, ids: Set<Long>) {
        val f = File(context.noBackupFilesDir, "speech-compare.json").also { file = it }
        if (!f.exists()) return
        runCatching { fromJson(f.readText()) }.onSuccess { _state.value = it }
        update { only(it, ids) }
    }

    @Synchronized
    fun update(change: (State) -> State) {
        val new = change(_state.value)
        if (new == _state.value) return
        _state.value = new
        val f = file ?: return
        // Whatever is newest when its turn comes
        saving.launch {
            val s = _state.value
            runCatching {
                if (s.first == null) f.delete()
                else File(f.path + ".tmp").let { it.writeText(toJson(s)); it.renameTo(f) }
            }
        }
    }

    fun judge(pair: Pair, id: Long, verdict: Verdict) = update {
        it.copy(verdicts = it.verdicts + (pair to it.verdicts[pair].orEmpty() + (id to verdict)))
    }

    fun startOver() = update { State() }

    /** Forgets the second run, to do it again with another model. */
    fun dropSecond() = update { it.copy(second = null, verdicts = it.verdicts.filterKeys { p -> p.b != Source.SECOND }) }

    private const val ALIKE_FROM = 5
    private const val MAX_CELLS = 4_000_000L
}
