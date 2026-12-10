package com.kamiclip.kaminarich

/**
 * Custom moment instructions: quick presets plus the user's own words.
 *
 * The instruction is passed to discovery, boundary and re-rank so the whole
 * pipeline looks for the same kind of moment. It never overrides the JSON
 * format, quote anchoring, or the duration budget.
 */
object PromptPresets {

    data class Preset(val id: String, val label: String, val instruction: String)

    val REACTION = Preset(
        id = "reaction",
        label = "Reaction + ketawa",
        instruction = "Ini video reaction. Ambil momen beserta reaksinya sampai ketawa selesai. " +
                "Mulai sebelum video yang direaksi tampil, akhiri setelah reaksi dan ketawa tuntas. " +
                "Jangan potong sebelum ketawa, dan jangan masuk ke reaction video berikutnya."
    )

    val FUNNY = Preset(
        id = "lucu",
        label = "Momen lucu",
        instruction = "Ambil momen paling lucu. Sertakan awal candaan dan ketawa sesudahnya sampai selesai, " +
                "jangan berhenti di tengah ketawa."
    )

    val HIGHLIGHT = Preset(
        id = "highlight",
        label = "Highlight umum",
        instruction = "Ambil momen paling menarik dan utuh: ada konteks, inti, dan akhir yang tuntas."
    )

    val ALL = listOf(REACTION, FUNNY, HIGHLIGHT)

    /** Which preset the current text matches, if any. */
    fun matching(text: String): Preset? =
        ALL.firstOrNull { it.instruction.trim() == text.trim() }

    /**
     * Reaction rules apply when the user asked for reaction/laughter moments,
     * either through the preset or in their own words.
     */
    fun isReactionMode(customPrompt: String, category: String = ""): Boolean {
        val t = customPrompt.lowercase()
        if (category.equals("reaction", ignoreCase = true)) return true
        return listOf("reaction", "reaksi", "ketawa", "tertawa", "ngakak")
            .any { it in t }
    }

    /** Block injected into every analysis prompt. Empty when user wrote nothing. */
    fun instructionBlock(customPrompt: String): String {
        val clean = customPrompt.trim().take(600)
        if (clean.isBlank()) return ""
        return """

            INSTRUKSI KHUSUS PENGGUNA (wajib diikuti, selama tidak melanggar format JSON,
            aturan salin kutipan, dan batas durasi):
            $clean
        """.trimIndent()
    }

    /** Extra boundary rules for reaction content, empty otherwise. */
    fun reactionBoundaryRules(customPrompt: String, category: String = ""): String {
        if (!isReactionMode(customPrompt, category)) return ""
        return """

            ATURAN KHUSUS REACTION:
            - Klip mulai SEBELUM video/konten yang direaksi tampil, supaya penonton tahu apa yang direaksi.
            - Klip berakhir SETELAH reaksi dan ketawa selesai, bukan sebelum puncak reaksi.
            - Jangan berhenti saat orangnya baru mau ketawa. Tunggu ketawanya tuntas, beri napas sesudahnya.
            - Jangan masuk ke reaction video berikutnya. Potongan scene sesudah ketawa adalah batas akhir alami.
            - Puncak suara terukur di bawah ini adalah petunjuk letak ketawa/reaksi.
        """.trimIndent()
    }
}
