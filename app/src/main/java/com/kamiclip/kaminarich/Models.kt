package com.kamiclip.kaminarich

import org.json.JSONObject

/**
 * One clip. Scores are 0-100 sub-scores from the boundary/QC stages; [score] is
 * the weighted overall value used for ranking.
 */
data class ClipSegment(
    val start: Double,
    val end: Double,
    val title: String,
    val reason: String,
    val score: Double,
    val category: String = "",
    val hook: String = "",
    val summary: String = "",
    val ending: String = "",
    val storyCompleteness: Int = 0,
    val hookStrength: Int = 0,
    val contextClarity: Int = 0,
    val engagement: Int = 0,
    val emotionalImpact: Int = 0,
    val standaloneQuality: Int = 0,
    val qualityStatus: String = "ok",
    val rejectionReasons: String = ""
) {
    val duration: Double get() = end - start

    fun toJson(): JSONObject = JSONObject().apply {
        put("start", start)
        put("end", end)
        put("title", title)
        put("reason", reason)
        put("score", score)
        put("category", category)
        put("hook", hook)
        put("summary", summary)
        put("ending", ending)
        put("story_completeness", storyCompleteness)
        put("hook_strength", hookStrength)
        put("context_clarity", contextClarity)
        put("engagement", engagement)
        put("emotional_impact", emotionalImpact)
        put("standalone_quality", standaloneQuality)
        put("quality_status", qualityStatus)
        put("rejection_reasons", rejectionReasons)
    }

    companion object {
        fun fromJson(o: JSONObject): ClipSegment = ClipSegment(
            start = o.optDouble("start", 0.0),
            end = o.optDouble("end", 0.0),
            title = o.optString("title", "Momen pilihan"),
            reason = o.optString("reason", ""),
            score = o.optDouble("score", 0.0),
            category = o.optString("category", ""),
            hook = o.optString("hook", ""),
            summary = o.optString("summary", ""),
            ending = o.optString("ending", ""),
            storyCompleteness = o.optInt("story_completeness", 0),
            hookStrength = o.optInt("hook_strength", 0),
            contextClarity = o.optInt("context_clarity", 0),
            engagement = o.optInt("engagement", 0),
            emotionalImpact = o.optInt("emotional_impact", 0),
            standaloneQuality = o.optInt("standalone_quality", 0),
            qualityStatus = o.optString("quality_status", "ok"),
            rejectionReasons = o.optString("rejection_reasons", "")
        )
    }
}

data class VideoSource(
    val file: String,
    val title: String,
    val duration: Double
)
