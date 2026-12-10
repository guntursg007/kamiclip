package com.kamiclip.kaminarich

import android.content.Context
import org.json.JSONArray
import kotlin.math.max
import kotlin.math.min

/**
 * Hierarchical Story-Aware Video Clipping.
 *
 * Stage 1  timeline      measured locally: cues, silences, contact sheets
 * Stage 2  chapters      LLM maps topic boundaries (text only)
 * Stage 3  discovery     LLM finds candidate moments per chapter (sheet images)
 * Stage 4  boundaries    LLM proposes, local snapper corrects to sentence/pause
 * Stage 5  QC            LLM inspects real frames of the cut clip
 *
 * Timestamps always come from the local timeline. The model only chooses which
 * story to tell and roughly where it lives.
 */
object StoryClipper {

    private const val SYSTEM_EDITOR =
        "You are a senior short-form video story editor. You reason about narrative structure, " +
                "not about isolated exciting sentences. You answer with valid JSON only, no markdown, " +
                "no commentary."

    /**
     * [count] = 0 means no clip limit: the model decides how many clips fit the
     * [targetSeconds] budget. The duration budget is always enforced.
     */
    data class Config(
        val baseUrl: String,
        val apiKey: String,
        val model: String,
        val count: Int,
        val targetSeconds: Int,
        val qc: Boolean = true,
        /** Return exactly [count] clips, or report an honest shortfall. */
        val strict: Boolean = false,
        /** Skip story analysis: cut every measured pause instead. */
        val autoCut: Boolean = false,
        /** User's own moment instruction, e.g. "ambil momen + ketawa". */
        val customPrompt: String = ""
    ) {
        val unlimited: Boolean get() = count <= 0

        /**
         * Hard ceiling for one clip. With a count, the budget is shared: 1.5x the
         * fair share. Without one, a clip may use up to half the whole budget so
         * a single long story still fits.
         */
        val maxPerClip: Double
            get() = if (unlimited) {
                (targetSeconds / 2.0).coerceIn(15.0, 180.0)
            } else {
                (targetSeconds.toDouble() / count * 1.5).coerceIn(6.0, 90.0)
            }

        /** How many clips the model is told to look for. */
        val hintCount: Int
            get() = if (unlimited) {
                // Roughly 20 s per clip, at least 3, at most 24.
                (targetSeconds / 20.0).toInt().coerceIn(3, 24)
            } else {
                count
            }
    }

    data class Progress(val stage: String, val pct: Int)

    /**
     * What the analysis produced, plus what the AI recommends the user render.
     * [advice] is filled before rendering so the user can choose the requested
     * budget or the suggested one.
     */
    data class Analysis(
        val clips: List<ClipSegment>,
        val advice: DurationAdvice.Advice,
        /** Clips the strict rule could not produce. 0 means the count was met. */
        val strictShortfall: Int = 0,
        /** Non-null in auto-cut mode: how much dead air was removed. */
        val autoCut: AutoCutter.Plan? = null
    )

    // ---- stage 2: semantic timeline -----------------------------------------

    private fun chapters(cfg: Config, tl: Timeline, onLog: (String) -> Unit): List<Pair<Double, Double>> {
        if (tl.lines.isEmpty()) {
            // No transcript (local file, no subtitles): even slices keep discovery
            // scoped. Frames carry the whole analysis in this mode.
            onLog(Lang.s(R.string.log_no_transcript))
            val n = max(1, (tl.duration / 120).toInt())
            return (0 until n).map { i ->
                (i * tl.duration / n) to ((i + 1) * tl.duration / n)
            }
        }
        val transcript = tl.window(0.0, tl.duration, limit = 24000)
        val parts = listOf(
            AiClient.Part.Text(
                """
                Peta struktur video ini. Durasi ${VttParser.fmtT(tl.duration)}.

                Tugas: bagi video menjadi chapter berdasarkan PERUBAHAN TOPIK dan alur cerita,
                bukan durasi seragam. Chapter harus mengikuti pembicaraan nyata.

                Aturan:
                - Setiap chapter minimal 20 detik, maksimal 1/3 durasi video.
                - Batas chapter diletakkan di jeda alami, bukan di tengah kalimat.
                - Jangan mengarang isi yang tidak ada di transkrip.
                - Jika satu cerita melintasi dua topik, tandai "spans_next": true.

                Balas JSON:
                {"chapters":[{"start":0,"end":85,"topic":"...","summary":"...","spans_next":false}]}

                TRANSKRIP:
                $transcript
                """.trimIndent()
            )
        )
        val json = try {
            AiClient.completeJson(cfg.baseUrl, cfg.apiKey, cfg.model, SYSTEM_EDITOR, parts, 0.1)
        } catch (e: Exception) {
            onLog(Lang.s(R.string.log_chapters_failed, e.message ?: ""))
            val n = max(1, (tl.duration / 120).toInt())
            return (0 until n).map { i -> (i * tl.duration / n) to ((i + 1) * tl.duration / n) }
        }
        val arr = json.optJSONArray("chapters") ?: JSONArray()
        val out = mutableListOf<Pair<Double, Double>>()
        for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue
            val s = c.optDouble("start", -1.0)
            val e = c.optDouble("end", -1.0)
            if (s < 0 || e <= s) continue
            out.add(s.coerceIn(0.0, tl.duration) to e.coerceIn(0.0, tl.duration))
        }
        if (out.isEmpty()) return listOf(0.0 to tl.duration)
        onLog(Lang.s(R.string.log_chapters, out.size))
        return out.sortedBy { it.first }
    }

    // ---- stage 3: moment discovery ------------------------------------------

    private data class Candidate(
        val time: Double,
        val chapterFrom: Double,
        val chapterTo: Double,
        val category: String,
        val why: String,
        val hook: String,
        val payoff: String,
        val confidence: Double,
        /** Exact transcript quote anchoring this moment, when the model gave one. */
        val quote: String = ""
    )

    private fun discover(
        cfg: Config,
        tl: Timeline,
        chapter: Pair<Double, Double>,
        onLog: (String) -> Unit
    ): List<Candidate> {
        val (from, to) = chapter
        val visualOnly = tl.lines.isEmpty()
        val parts = mutableListOf<AiClient.Part>()
        val transcriptBlock = if (visualOnly) {
            Lang.s(R.string.prompt_no_transcript)
        } else {
            Lang.s(R.string.prompt_transcript_block, tl.window(from, to, limit = 9000))
        }
        parts.add(
            AiClient.Part.Text(
                """
                Chapter ini: ${VttParser.fmtT(from)} - ${VttParser.fmtT(to)}.

                Cari SEMUA momen yang berpotensi jadi klip pendek menarik di dalam chapter ini.
                Kamu BELUM menentukan batas akhir klip. Cukup tandai titik intinya.

                Kategori yang dicari: strong_hook, emotional, humor, insight, debate, payoff,
                opinion_bomb, revelation, conflict, quotable, practical_value, reaction.

                Untuk setiap kandidat berikan:
                - time: detik (dari awal video, angka desimal seperti 120.5) tempat inti momen terjadi.
                  Timestamp transkrip di bawah adalah detik desimal dalam kurung siku.
                - quote: SALIN PERSIS satu kalimat dari transkrip di inti momen itu, kata per kata.
                  Ini jangkar utama; time hanya perkiraan.
                - category
                - why: kenapa menarik, satu kalimat
                - hook: kalimat pembuka yang memancing
                - payoff: bagaimana momen itu tuntas
                - confidence: 0-1

                Aturan:
                - Maksimal ${if (cfg.unlimited) 10 else 6} kandidat, hanya yang benar-benar layak.
                - Sebar di seluruh chapter, jangan menumpuk di awal.
                - Jangan mengarang isi yang tidak terlihat atau tidak terbaca.
                - Momen harus utuh: ada awal konteks dan akhir yang tuntas, bukan potongan kalimat.
                - Jika chapter tidak punya momen layak, balas {"candidates":[]}.

                Sinyal terukur di chapter ini (detik): puncak suara/reaksi ${signalList(tl.energyPeaks.map { it.first }, from, to)};
                potongan scene ${signalList(tl.sceneCuts, from, to)}.
                Sinyal ini petunjuk, bukan perintah: momen dekat puncak suara sering reaksi asli.
                ${PromptPresets.instructionBlock(cfg.customPrompt)}
                ${PromptPresets.reactionBoundaryRules(cfg.customPrompt)}
                Jika instruksi pengguna meminta jenis momen tertentu, hanya kandidat yang
                sesuai instruksi itu yang layak; momen lain yang tidak sesuai jangan dimasukkan.

                Balas JSON: {"candidates":[{"time":120.5,"quote":"...","category":"insight","why":"...","hook":"...","payoff":"...","confidence":0.8}]}

                $transcriptBlock
                """.trimIndent()
            )
        )
        // Contact sheets covering this chapter, capped so payload stays small.
        // Without subtitles the frames are the only evidence, so allow more.
        val sheets = tl.sheets.filter { s ->
            val sEnd = s.startTime + s.interval * 8
            sEnd >= from && s.startTime <= to
        }.take(if (visualOnly) 6 else 4)
        sheets.forEach { s ->
            parts.add(
                AiClient.Part.Text(
                    "Contact sheet ${s.index}: 9 frame berurutan, tiap frame jarak " +
                            "${"%.1f".format(s.interval)} detik, mulai ${VttParser.fmtT(s.startTime)}."
                )
            )
            parts.add(AiClient.Part.Image(s.path))
        }

        val json = try {
            AiClient.completeJson(cfg.baseUrl, cfg.apiKey, cfg.model, SYSTEM_EDITOR, parts, 0.3)
        } catch (e: Exception) {
            onLog(Lang.s(R.string.log_discovery_failed, VttParser.fmtT(from), e.message?.take(120) ?: ""))
            return emptyList()
        }
        val arr = json.optJSONArray("candidates") ?: JSONArray()
        val out = mutableListOf<Candidate>()
        for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue
            val t = c.optDouble("time", -1.0)
            if (t < 0 || t < from - 30 || t > to + 30) continue
            val quote = c.optString("quote", "").take(300)
            // The quote is the anchor: its measured cue time beats the model's
            // guessed timestamp. No match means the moment may be invented,
            // so its confidence is cut instead of trusting it blindly.
            val anchored = if (tl.lines.isNotEmpty()) {
                BoundarySnapper.findQuote(tl.lines, quote, t)
            } else {
                null
            }
            val realTime = anchored?.start ?: t
            if (realTime < from - 30 || realTime > to + 30) continue
            out.add(
                Candidate(
                    time = realTime.coerceIn(0.0, tl.duration),
                    chapterFrom = from,
                    chapterTo = to,
                    category = c.optString("category", "insight"),
                    why = c.optString("why", "").take(240),
                    hook = c.optString("hook", "").take(200),
                    payoff = c.optString("payoff", "").take(200),
                    confidence = c.optDouble("confidence", 0.5) *
                            if (tl.lines.isEmpty() || anchored != null) 1.0 else 0.65,
                    quote = quote
                )
            )
        }
        return out
    }

    // ---- stage 4: boundary optimization -------------------------------------

    private fun optimizeBoundary(
        cfg: Config,
        tl: Timeline,
        cand: Candidate,
        minLen: Double,
        maxLen: Double,
        onLog: (String) -> Unit
    ): ClipSegment? {
        // No subtitles: there is no sentence to snap to, and a model asked for
        // timestamps without text invents them. Use the measured audio pauses.
        if (tl.lines.isEmpty()) {
            // A visual-only clip has no sentence to justify 40+ seconds, so the
            // floor stays small even when the budget allows long clips.
            val floor = minLen.coerceIn(6.0, 20.0)
            val win = BoundarySnapper.silenceWindow(cand.time, tl.silences, tl.duration, floor, maxLen)
            if (win == null) {
                onLog(Lang.s(R.string.log_no_pause, VttParser.fmtT(cand.time)))
                return null
            }
            var (s0, e0) = win
            if (PromptPresets.isReactionMode(cfg.customPrompt, cand.category)) {
                s0 = BoundarySnapper.reactionStart(s0, tl.sceneCuts)
                e0 = BoundarySnapper.reactionEnd(
                    e0, tl.energyPeaks, tl.sceneCuts, tl.duration, s0 + maxLen + 12.0
                )
            }
            onLog(
                Lang.s(
                    R.string.log_pause_clip,
                    VttParser.fmtT(s0), VttParser.fmtT(e0)
                )
            )
            return ClipSegment(
                start = s0,
                end = e0,
                title = cand.hook.ifBlank { Lang.s(R.string.clip_default_title) }.take(90),
                reason = cand.why.take(300),
                score = (cand.confidence.coerceIn(0.0, 1.0)) * 100.0,
                category = cand.category,
                hook = cand.hook.take(200),
                summary = cand.why.take(400),
                ending = "",
                // 0 = not scored. The text-based gates cannot judge a video with
                // no speech, so they must not reject these clips.
                storyCompleteness = 0,
                hookStrength = 0,
                contextClarity = 0,
                engagement = 0,
                emotionalImpact = 0,
                standaloneQuality = 0,
                qualityStatus = "ok",
                rejectionReasons = ""
            )
        }

        val probeFrom = max(0.0, cand.time - 45)
        val probeTo = min(tl.duration, cand.time + 45)
        val parts = listOf(
            AiClient.Part.Text(
                """
                Kamu editor cerita. Kandidat momen di detik ${"%.1f".format(cand.time)}.
                Kategori: ${cand.category}. Alasan: ${cand.why}
                Hook: ${cand.hook}
                Payoff: ${cand.payoff}

                Tugas: tentukan batas klip yang membuat cerita UTUH dan bisa berdiri sendiri.

                Cari:
                1. Awal konteks: kalimat/pertanyaan yang membuat momen ini bisa dipahami penonton baru.
                2. Inti momen.
                3. Akhir alami: tempat gagasan/cerita selesai.

                Larangan keras:
                - Jangan memotong di tengah kalimat.
                - Jangan mulai sebelum konteks yang dibutuhkan.
                - Jangan berhenti sebelum payoff selesai.
                - Jangan pakai durasi tetap. Kelengkapan cerita lebih penting daripada durasi.
                - Jangan mengarang timestamp di luar rentang transkrip yang diberikan.

                BATAS KERAS: klip ini tidak boleh lebih dari ${maxLen.toInt()} detik.
                Total semua klip dibatasi ${cfg.targetSeconds} detik untuk ${cfg.hintCount} klip.
                Ideal ${minLen.toInt()}-${maxLen.toInt()} detik. Ringkas cerita bila perlu,
                tapi jangan pernah melewati batas keras.

                Balas JSON:
                {"start":112.4,"end":168.9,"start_quote":"kalimat pertama klip, salin persis",
                 "end_quote":"kalimat terakhir klip, salin persis",
                 "title":"...","category":"...","hook":"...","summary":"...","ending":"...",
                 "story_completeness":85,"hook_strength":80,"context_clarity":90,"engagement":75,
                 "emotional_impact":70,"standalone_quality":85,"confidence":0.8}
                start/end adalah detik desimal. start_quote dan end_quote wajib salinan persis
                dari transkrip, karena batas akhir ditentukan dari kutipan itu.

                ${PromptPresets.instructionBlock(cfg.customPrompt)}
                ${PromptPresets.reactionBoundaryRules(cfg.customPrompt, cand.category)}
                Sinyal terukur sekitar momen (detik): puncak suara/reaksi ${signalList(tl.energyPeaks.map { it.first }, probeFrom, probeTo)};
                potongan scene ${signalList(tl.sceneCuts, probeFrom, probeTo)}.

                Semua skor 0-100. story_completeness menilai apakah cerita tuntas.
                context_clarity menilai apakah penonton baru paham tanpa video asli.

                TRANSKRIP SEKITAR:
                ${tl.window(probeFrom, probeTo, limit = 7000)}
                """.trimIndent()
            )
        )

        val json = try {
            AiClient.completeJson(cfg.baseUrl, cfg.apiKey, cfg.model, SYSTEM_EDITOR, parts, 0.2)
        } catch (e: Exception) {
            onLog(Lang.s(R.string.log_boundary_failed, VttParser.fmtT(cand.time), e.message?.take(100) ?: ""))
            return null
        }

        var rawStart = json.optDouble("start", cand.time - 10)
        var rawEnd = json.optDouble("end", cand.time + 10)
        // Quote anchoring: the exact first/last sentence beats guessed times.
        BoundarySnapper.findQuote(tl.lines, json.optString("start_quote", ""), rawStart)
            ?.let { rawStart = it.start }
        BoundarySnapper.findQuote(tl.lines, json.optString("end_quote", ""), rawEnd)
            ?.let { rawEnd = it.end }
        if (rawEnd <= rawStart) return null

        // Local correction: the model gives intent, the timeline gives truth.
        var start = tl.snapStart(rawStart)
        var end = tl.snapEnd(rawEnd)

        // Reaction clips: start before the reacted content appears and end
        // after the laugh, anchored on measured peaks/scene cuts. The laugh
        // may need a little room past the per-clip cap; cutting it off is
        // exactly the failure the user reported.
        val reaction = PromptPresets.isReactionMode(cfg.customPrompt, cand.category)
        if (reaction) {
            start = BoundarySnapper.reactionStart(start, tl.sceneCuts)
            end = BoundarySnapper.reactionEnd(
                end, tl.energyPeaks, tl.sceneCuts, tl.duration, start + maxLen + 12.0
            )
        }

        // Hard cap: the model routinely overshoots, so clamp to a real sentence edge.
        val hardMax = start + if (reaction) maxLen + 12.0 else maxLen
        if (end > hardMax) {
            val fitted = tl.fitEnd(start, hardMax - start)
            if (fitted != null) {
                onLog(
                    Lang.s(
                        R.string.log_shortened,
                        (hardMax - start).toInt(), VttParser.fmtT(start), VttParser.fmtT(fitted)
                    )
                )
                end = fitted
            } else {
                onLog(Lang.s(R.string.log_no_sentence_end, maxLen.toInt()))
                return null
            }
        }
        if (end - start < 4.0) return null

        return ClipSegment(
            start = start,
            end = end,
            title = json.optString("title", "Momen pilihan").take(90),
            reason = json.optString("summary", cand.why).take(300),
            score = 0.0,
            category = json.optString("category", cand.category),
            hook = json.optString("hook", cand.hook).take(200),
            summary = json.optString("summary", "").take(400),
            ending = json.optString("ending", "").take(200),
            storyCompleteness = json.optInt("story_completeness", 0).coerceIn(0, 100),
            hookStrength = json.optInt("hook_strength", 0).coerceIn(0, 100),
            contextClarity = json.optInt("context_clarity", 0).coerceIn(0, 100),
            engagement = json.optInt("engagement", 0).coerceIn(0, 100),
            emotionalImpact = json.optInt("emotional_impact", 0).coerceIn(0, 100),
            standaloneQuality = json.optInt("standalone_quality", 0).coerceIn(0, 100)
        )
    }

    // ---- stage 5: QC on the real cut ----------------------------------------

    private fun qc(
        cfg: Config,
        tl: Timeline,
        clip: ClipSegment,
        sourceFile: String,
        ctx: Context,
        onLog: (String) -> Unit
    ): ClipSegment {
        val frames = Timeline.clipFrames(ctx, sourceFile, clip.start, clip.end)
        if (frames.isEmpty()) return clip

        val visualOnly = tl.lines.isEmpty()
        val parts = mutableListOf<AiClient.Part>()
        val qcBody = if (visualOnly) {
            Lang.s(
                R.string.prompt_qc_visual,
                "%.1f".format(clip.start), "%.1f".format(clip.end),
                clip.title, clip.summary
            )
        } else {
            Lang.s(
                R.string.prompt_qc_text,
                "%.1f".format(clip.start), "%.1f".format(clip.end),
                clip.title, clip.summary,
                tl.window(clip.start, clip.end, limit = 5000)
            )
        }
        parts.add(AiClient.Part.Text(qcBody))
        frames.forEach { (path, t) ->
            parts.add(AiClient.Part.Text("Frame detik ${"%.1f".format(t)}"))
            parts.add(AiClient.Part.Image(path))
        }

        val json = try {
            AiClient.completeJson(cfg.baseUrl, cfg.apiKey, cfg.model, SYSTEM_EDITOR, parts, 0.15)
        } catch (e: Exception) {
            onLog(Lang.s(R.string.log_qc_skipped, clip.title.take(30), e.message?.take(100) ?: ""))
            return clip
        }

        val passed = json.optBoolean("passed", true)
        val issues = json.optJSONArray("issues") ?: JSONArray()
        val issueText = (0 until issues.length())
            .mapNotNull { issues.optJSONObject(it)?.optString("description") }
            .joinToString("; ").take(300)

        if (passed) {
            return clip.copy(qualityStatus = "ok", rejectionReasons = "")
        }

        val sStart = json.optDouble("suggested_start", clip.start)
        val sEnd = json.optDouble("suggested_end", clip.end)
        if (sEnd > sStart + 4) {
            // No subtitles means no sentence edges: clamp to the measured pauses
            // instead of snapping to text that does not exist.
            val fixedStart = if (visualOnly) {
                BoundarySnapper.silenceWindow(sStart, tl.silences, tl.duration)?.first ?: sStart
            } else {
                tl.snapStart(sStart)
            }
            val fixedEnd = if (visualOnly) {
                BoundarySnapper.silenceWindow(sEnd, tl.silences, tl.duration)?.second ?: sEnd
            } else {
                tl.snapEnd(sEnd)
            }
            val guardedEnd = if (PromptPresets.isReactionMode(cfg.customPrompt, clip.category)) {
                BoundarySnapper.reactionEnd(
                    fixedEnd, tl.energyPeaks, tl.sceneCuts, tl.duration, fixedStart + cfg.maxPerClip + 12.0
                )
            } else {
                fixedEnd
            }
            if (guardedEnd - fixedStart > 4) {
                onLog(
                    Lang.s(
                        R.string.log_qc_fixed,
                        VttParser.fmtT(clip.start), VttParser.fmtT(clip.end),
                        VttParser.fmtT(fixedStart), VttParser.fmtT(guardedEnd)
                    )
                )
                return clip.copy(
                    start = fixedStart,
                    end = guardedEnd,
                    qualityStatus = "fixed",
                    rejectionReasons = issueText
                )
            }
        }
        return clip.copy(qualityStatus = "flagged", rejectionReasons = issueText)
    }

    /**
     * Deterministic fallback for videos without subtitles: the longest audio
     * pauses become candidate centres. This is a real measurement from the file,
     * not a guess, so it is honest to use when the model returns nothing.
     */
    private fun pauseCandidates(tl: Timeline, cfg: Config): List<Candidate> {
        if (tl.silences.isEmpty()) return emptyList()
        val want = cfg.hintCount.coerceIn(3, 12)
        val step = (tl.duration / want).coerceAtLeast(8.0)
        val out = mutableListOf<Candidate>()
        for (i in 0 until want) {
            val centre = (i + 0.5) * step
            if (centre >= tl.duration) break
            val near = tl.silences.minByOrNull {
                kotlin.math.abs((it.first + it.second) / 2 - centre)
            } ?: continue
            val mid = (near.first + near.second) / 2
            if (out.any { kotlin.math.abs(it.time - mid) < step * 0.4 }) continue
            out.add(
                Candidate(
                    time = mid,
                    chapterFrom = (mid - step / 2).coerceAtLeast(0.0),
                    chapterTo = (mid + step / 2).coerceAtMost(tl.duration),
                    category = "payoff",
                    why = Lang.s(R.string.fallback_why),
                    hook = "",
                    payoff = "",
                    confidence = 0.5
                )
            )
        }
        return out
    }

    private fun signalList(times: List<Double>, from: Double, to: Double): String {
        val inside = times.filter { it in from..to }.take(20)
        return if (inside.isEmpty()) "tidak ada"
        else inside.joinToString(", ") { "%.0f".format(it) }
    }

    /**
     * Deterministic signal bonus: a clip containing a measured loud peak, or
     * opening/closing near a shot change, is more likely a real moment than
     * one the model picked from text alone.
     */
    private fun signalBonus(c: ClipSegment, tl: Timeline): Double {
        var bonus = 0.0
        if (tl.energyPeaks.any { it.first in c.start..c.end }) bonus += 8.0
        if (tl.sceneCuts.any { kotlin.math.abs(it - c.start) <= 1.5 }) bonus += 3.0
        if (tl.sceneCuts.any { kotlin.math.abs(it - c.end) <= 1.5 }) bonus += 3.0
        return bonus
    }

    /**
     * Global re-rank: candidates were scored chapter by chapter, so a weak
     * chapter's best can outrank a strong chapter's second. One call ranks
     * them against each other. Concept from open-source clippers that rank
     * globally after per-chunk discovery (AI-Youtube-Shorts-Generator and
     * Clippy, both MIT), reimplemented here.
     */
    private fun globalRerank(
        cfg: Config,
        tl: Timeline,
        clips: List<ClipSegment>,
        onLog: (String) -> Unit
    ): List<ClipSegment> {
        if (clips.size < 3) return clips
        val list = clips.mapIndexed { i, c ->
            val snippet = tl.textBetween(c.start, c.end).take(220)
            "$i. [${"%.0f".format(c.start)}-${"%.0f".format(c.end)}] ${c.title} " +
                    "(skor ${"%.0f".format(c.score)}, ${c.category}) $snippet"
        }.joinToString("\n")
        val parts = listOf(
            AiClient.Part.Text(
                """
                Urutkan kandidat klip ini dari yang paling layak ditonton sampai paling lemah.
                Nilai: hook di detik pertama, cerita utuh, payoff tuntas, bisa dipahami penonton baru.
                Jangan ubah isinya, cukup urutan nomornya.
                ${PromptPresets.instructionBlock(cfg.customPrompt)}
                ${PromptPresets.reactionBoundaryRules(cfg.customPrompt)}
                Klip yang paling sesuai instruksi pengguna dan reaksinya tuntas sampai ketawa
                selesai harus di urutan atas; klip yang berhenti sebelum puncak reaksi turunkan.

                $list

                Balas JSON: {"order":[2,0,1]}
                """.trimIndent()
            )
        )
        val json = try {
            AiClient.completeJson(cfg.baseUrl, cfg.apiKey, cfg.model, SYSTEM_EDITOR, parts, 0.1)
        } catch (e: Exception) {
            onLog("Re-rank global dilewati: ${e.message?.take(80) ?: ""}")
            return clips
        }
        val arr = json.optJSONArray("order") ?: return clips
        val order = (0 until arr.length()).map { arr.optInt(it, -1) }
            .filter { it in clips.indices }.distinct()
        if (order.size < 3) return clips
        onLog("Re-rank global: ${order.size} kandidat dibandingkan ulang.")
        return clips.mapIndexed { i, c ->
            val rank = order.indexOf(i)
            val bonus = if (rank < 0) 0.0
            else (order.size - rank).toDouble() / order.size * 8.0
            c.copy(score = c.score + bonus)
        }
    }

    // ---- scoring ------------------------------------------------------------

    private fun weighted(c: ClipSegment): Double =
        c.storyCompleteness * 0.30 +
                c.hookStrength * 0.20 +
                c.contextClarity * 0.20 +
                c.engagement * 0.15 +
                c.emotionalImpact * 0.10 +
                c.standaloneQuality * 0.05

    /**
     * A clip with all sub-scores at 0 was never scored by the text pipeline
     * (visual-only source). Those gates do not apply, so they must not reject it.
     */
    private fun hardReject(c: ClipSegment): String? {
        val unscored = c.storyCompleteness == 0 &&
                c.contextClarity == 0 &&
                c.hookStrength == 0
        return when {
            !unscored && c.storyCompleteness in 1..69 ->
                Lang.s(R.string.reject_story, c.storyCompleteness)
            !unscored && c.contextClarity in 1..64 ->
                Lang.s(R.string.reject_context, c.contextClarity)
            c.qualityStatus == "flagged" ->
                Lang.s(R.string.reject_qc, c.rejectionReasons)
            else -> null
        }
    }

    // ---- orchestration ------------------------------------------------------

    fun run(
        ctx: Context,
        cfg: Config,
        source: VideoSource,
        transcript: String,
        onLog: (String) -> Unit,
        onProgress: (Progress) -> Unit
    ): Analysis {
        // Weights follow real cost: discovery and boundaries are the LLM calls.
        val plan = ProgressPlan(
            listOf(
                ProgressPlan.Stage("timeline", 8.0),
                ProgressPlan.Stage("chapters", 10.0),
                ProgressPlan.Stage("discovery", 34.0),
                ProgressPlan.Stage("boundaries", 30.0),
                ProgressPlan.Stage("qc", 14.0),
                ProgressPlan.Stage("select", 4.0)
            )
        )
        onProgress(Progress(Lang.s(R.string.stage_timeline), plan.stage("timeline")))
        val tl = Timeline.build(ctx, source.file, source.duration, transcript, onLog)
        if (tl.lines.isEmpty() && tl.sheets.isEmpty()) {
            throw RuntimeException(Lang.s(R.string.err_no_transcript))
        }
        onProgress(Progress(Lang.s(R.string.stage_timeline), plan.at(1.0)))

        // Buang jeda no longer replaces analysis. It is a render deliverable:
        // the AI still picks moments, and rendering adds a pause-removed file.

        // Stage 2
        val chapters = chapters(cfg, tl, onLog)
        onProgress(Progress(Lang.s(R.string.stage_chapters), plan.stage("chapters")))

        // Stage 3
        val candidates = mutableListOf<Candidate>()
        chapters.forEachIndexed { i, ch ->
            // Overlap neighbours by 30 s so a moment on a chapter border is
            // seen whole by at least one pass. Dedupe later removes doubles.
            val widened = max(0.0, ch.first - 30.0) to min(tl.duration, ch.second + 30.0)
            val found = discover(cfg, tl, widened, onLog)
            candidates.addAll(found)
            onProgress(
                Progress(
                    Lang.s(R.string.stage_discovery),
                    plan.at((i + 1).toDouble() / chapters.size)
                )
            )
        }
        if (candidates.isEmpty()) {
            // Visual-only video and the model saw nothing: fall back to the
            // measured pauses instead of failing the whole job.
            if (tl.lines.isEmpty()) {
                val fallback = pauseCandidates(tl, cfg)
                if (fallback.isNotEmpty()) {
                    onLog(Lang.s(R.string.log_pause_fallback, fallback.size))
                    candidates.addAll(fallback)
                }
            }
            if (candidates.isEmpty()) {
                throw RuntimeException(
                    Lang.s(
                        if (tl.lines.isEmpty()) R.string.err_no_moments_visual
                        else R.string.err_no_moments
                    )
                )
            }
        }
        // Measured reaction peaks the model may have missed become candidates
        // too, spaced away from moments already found.
        for (peak in tl.energyPeaks.sortedByDescending { it.second }) {
            if (candidates.size >= 60) break
            if (candidates.any { kotlin.math.abs(it.time - peak.first) < 12.0 }) continue
            candidates.add(
                Candidate(
                    time = peak.first,
                    chapterFrom = max(0.0, peak.first - 60.0),
                    chapterTo = min(tl.duration, peak.first + 60.0),
                    category = "reaction",
                    why = "Puncak suara terukur di detik ${"%.0f".format(peak.first)}",
                    hook = "",
                    payoff = "",
                    confidence = 0.62
                )
            )
            if (candidates.count { it.category == "reaction" } >= 6) break
        }
        onLog(Lang.s(R.string.log_candidates, candidates.size))

        // Keep the strongest few per chapter so boundary calls stay cheap.
        // Without subtitles every pause is its own chapter, so the per-chapter
        // cap would starve the list; keep one per group there instead.
        val perGroup = if (tl.lines.isEmpty()) 1 else 3
        val perChapter = candidates.groupBy { it.chapterFrom }
            .values.flatMap { list -> list.sortedByDescending { it.confidence }.take(perGroup) }
            .sortedByDescending { it.confidence }
            .take(if (cfg.unlimited) 40 else max(cfg.count * 2, 6))

        // Stage 4
        // Both bounds come from the user's budget, so the model cannot inflate them.
        val minLen = max(4.0, cfg.maxPerClip * 0.5)
        val maxLen = cfg.maxPerClip
        val optimized = mutableListOf<ClipSegment>()
        onProgress(Progress(Lang.s(R.string.stage_boundaries, 0, perChapter.size), plan.stage("boundaries")))
        perChapter.forEachIndexed { i, cand ->
            optimizeBoundary(cfg, tl, cand, minLen, maxLen, onLog)?.let { optimized.add(it) }
            onProgress(
                Progress(
                    Lang.s(R.string.stage_boundaries, i + 1, perChapter.size),
                    plan.at((i + 1).toDouble() / perChapter.size)
                )
            )
        }
        if (optimized.isEmpty()) throw RuntimeException(Lang.s(R.string.err_no_boundaries))

        // Deduplicate overlaps, keep best score first.
        // Text sub-scores only exist when there is speech. Without it, the
        // confidence from discovery is the only ranking signal we have.
        val fused = optimized.map { c ->
            val hasText = c.storyCompleteness + c.contextClarity + c.hookStrength > 0
            val base = if (hasText) weighted(c) else c.score
            c.copy(score = base * 0.88 + signalBonus(c, tl))
        }
        val scored = globalRerank(cfg, tl, fused, onLog)
            .sortedByDescending { it.score }
        val kept = mutableListOf<ClipSegment>()
        for (c in scored) {
            if (kept.any { overlapRatio(c, it) > 0.25 }) continue
            kept.add(c)
        }

        // Stage 5
        val qcList = mutableListOf<ClipSegment>()
        if (cfg.qc) {
            onProgress(Progress(Lang.s(R.string.stage_qc, 0, kept.size), plan.stage("qc")))
            kept.forEachIndexed { i, c ->
                qcList.add(qc(cfg, tl, c, source.file, ctx, onLog))
                onProgress(
                    Progress(
                        Lang.s(R.string.stage_qc, i + 1, kept.size),
                        plan.at((i + 1).toDouble() / kept.size)
                    )
                )
            }
        } else {
            qcList.addAll(kept)
        }

        // Final selection: hard rejection, then trim to the duration budget.
        onProgress(Progress(Lang.s(R.string.stage_selecting), plan.stage("select")))
        val survivors = mutableListOf<ClipSegment>()
        for (c in qcList.sortedByDescending { it.score }) {
            val why = hardReject(c)
            if (why != null) {
                onLog(Lang.s(R.string.log_rejected, c.title.take(40), why))
                continue
            }
            if (survivors.any { overlapRatio(c, it) > 0.2 }) continue
            survivors.add(c)
        }
        if (survivors.isEmpty()) {
            // Never return nothing: fall back to the best clip, trimmed to budget.
            val best = qcList.maxByOrNull { it.score }
                ?: throw RuntimeException(Lang.s(R.string.err_no_qc_pass))
            onLog(Lang.s(R.string.log_qc_fallback))
            val capped = if (best.duration > cfg.targetSeconds) {
                val fitted = tl.fitEnd(best.start, cfg.targetSeconds.toDouble())
                if (fitted != null) best.copy(end = fitted) else best
            } else {
                best
            }
            val only = listOf(capped.copy(qualityStatus = "flagged"))
            return Analysis(only, audit(cfg, tl, only, onLog), 0)
        }

        // Strict mode needs every usable clip, so the pool must not be trimmed
        // to the budget before the count is satisfied.
        val advice = audit(cfg, tl, survivors, onLog)
        val poolSeconds = if (cfg.strict) {
            survivors.sumOf { it.duration }
        } else {
            max(cfg.targetSeconds, advice.suggested).toDouble()
        }
        val poolCount = if (cfg.strict) {
            survivors.size
        } else {
            max(cfg.count, advice.suggestedCount)
        }

        // Hard budget: count and total seconds are limits, not hints.
        val budget = ClipBudget.fit(
            candidates = survivors,
            maxCount = poolCount,
            maxTotal = poolSeconds,
            minClip = 4.0
        ) { c, remaining ->
            if (PromptPresets.isReactionMode(cfg.customPrompt, c.category) &&
                remaining < c.duration
            ) {
                // Trimming would cut the laugh the boundary stage protected.
                return@fit null
            }
            val fitted = tl.fitEnd(c.start, remaining)
            if (fitted != null) {
                onLog(
                    Lang.s(
                        R.string.log_trimmed,
                        VttParser.fmtT(c.start), VttParser.fmtT(c.end), VttParser.fmtT(fitted)
                    )
                )
                c.copy(end = fitted)
            } else {
                null
            }
        }
        var chosen = budget.clips
        if (budget.dropped > 0) {
            val limit = if (cfg.unlimited) Lang.s(R.string.limit_seconds, cfg.targetSeconds)
            else Lang.s(R.string.limit_both, cfg.count, cfg.targetSeconds)
            onLog(Lang.s(R.string.log_dropped, budget.dropped, limit))
        }

        // Strict mode: exactly the count the user asked for, or an honest
        // shortfall in the log. It never pads with clips that do not exist.
        var shortfall = 0
        if (cfg.strict && cfg.count > 0) {
            val strict = StrictSelector.enforce(
                clips = survivors,
                target = cfg.count,
                minLen = 4.0,
                silences = tl.silences,
                duration = tl.duration
            )
            chosen = strict.clips
            shortfall = strict.shortfall
            if (strict.split > 0) onLog(Lang.s(R.string.log_strict_split, strict.split))
            if (shortfall > 0) {
                onLog(Lang.s(R.string.log_strict_short, cfg.count, chosen.size, shortfall))
            } else {
                onLog(Lang.s(R.string.log_strict_ok, chosen.size))
            }
        }

        // Strict mode fixes the count, so the render budget must not trim it
        // back down. The advice then reports the exact strict total.
        val finalAdvice = if (cfg.strict && cfg.count > 0) {
            DurationAdvice.Advice(
                requested = kotlin.math.ceil(chosen.sumOf { it.duration }).toInt().coerceAtLeast(1),
                suggested = kotlin.math.ceil(chosen.sumOf { it.duration }).toInt().coerceAtLeast(1),
                requestedCount = chosen.size,
                suggestedCount = chosen.size,
                reason = "",
                matches = true
            )
        } else {
            advice
        }

        onLog(Lang.s(R.string.log_final, chosen.size, "%.0f".format(chosen.sumOf { it.duration })))
        onProgress(Progress(Lang.s(R.string.stage_analyzed, chosen.size), plan.done()))
        return Analysis(chosen.sortedBy { it.start }, finalAdvice, shortfall)
    }

    /**
     * Asks the model whether the requested budget suits this material, then
     * clamps its answer to what the clips can actually fill. A failed call is
     * not fatal: the deterministic recommendation is used instead.
     */
    private fun audit(
        cfg: Config,
        tl: Timeline,
        clips: List<ClipSegment>,
        onLog: (String) -> Unit
    ): DurationAdvice.Advice {
        val base = DurationAdvice.compute(cfg.targetSeconds, cfg.count, clips)
        if (clips.isEmpty()) return base
        val list = clips.take(12).joinToString("\n") { c ->
            "- ${VttParser.fmtT(c.start)}-${VttParser.fmtT(c.end)} " +
                    "(${"%.0f".format(c.duration)} dtk, skor ${"%.0f".format(c.score)}): ${c.title}"
        }
        val parts = listOf(
            AiClient.Part.Text(
                Lang.s(
                    R.string.prompt_audit,
                    cfg.targetSeconds, if (cfg.unlimited) "otomatis" else cfg.count.toString(),
                    clips.size, "%.0f".format(clips.sumOf { it.duration }), list
                )
            )
        )
        val json = try {
            AiClient.completeJson(cfg.baseUrl, cfg.apiKey, cfg.model, SYSTEM_EDITOR, parts, 0.2)
        } catch (e: Exception) {
            onLog(Lang.s(R.string.log_audit_skipped, e.message?.take(100) ?: ""))
            return base
        }
        val secs = json.optInt("suggested_seconds", 0)
        val cnt = json.optInt("suggested_count", 0)
        val reason = json.optString("reason", "")
        val advice = DurationAdvice.fromModel(base, secs, cnt, reason, clips)
        if (advice.matches) {
            onLog(Lang.s(R.string.log_audit_ok, advice.requested))
        } else {
            onLog(
                Lang.s(
                    R.string.log_audit_advice,
                    advice.requested, advice.suggested, advice.reason.take(160)
                )
            )
        }
        return advice
    }

    private fun overlapRatio(a: ClipSegment, b: ClipSegment): Double {
        val inter = max(0.0, min(a.end, b.end) - max(a.start, b.start))
        val shortest = min(a.duration, b.duration).coerceAtLeast(0.001)
        return inter / shortest
    }
}
