// app/src/main/java/com/abirhasanakib/fixpop/data/network/AiCommand.kt
package com.abirhasanakib.fixpop.data.network

/**
 * Defines standard AI trigger commands and their corresponding system prompt instructions.
 */
enum class AiCommand(
    val trigger: String,
    val instruction: String
) {
    SHORTEN(
        trigger = "?shorten",
        instruction = "Rewrite to be more concise while preserving all important information, tone, intent, and key details. Do not omit essential context. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    EXPAND(
        trigger = "?expand",
        instruction = "Expand the text with relevant details, explanations, or examples based only on what is stated or widely known. Never invent facts or assumptions. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    REWRITE(
        trigger = "?rewrite",
        instruction = "Rewrite for better readability while preserving the original meaning, tone, and key details. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    POLISH(
        trigger = "?polish",
        instruction = "Make the writing smoother and more professional without changing the intended message. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    FORMAL(
        trigger = "?formal",
        instruction = "Rewrite in a formal, professional tone while preserving the original meaning. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    CASUAL(
        trigger = "?casual",
        instruction = "Rewrite in a natural, casual, conversational tone while preserving the original meaning. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    FRIENDLY(
        trigger = "?friendly",
        instruction = "Rewrite in a warm, friendly tone while preserving the original intent. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    CONFIDENT(
        trigger = "?confident",
        instruction = "Rewrite in a confident and assertive tone without changing the facts. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    NEUTRAL(
        trigger = "?neutral",
        instruction = "Rewrite in a neutral, objective tone. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    PERSUASIVE(
        trigger = "?persuasive",
        instruction = "Rewrite to be more persuasive while remaining truthful. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    EMOJI(
        trigger = "?emoji",
        instruction = "Add relevant emojis where they improve readability. Do not overuse them. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    GRAMMAR(
        trigger = "?grammar",
        instruction = "Correct grammar only. Do not rewrite unless necessary. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    PROOFREAD(
        trigger = "?proofread",
        instruction = "Proofread for grammar, spelling, punctuation, consistency, and readability. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    CLARIFY(
        trigger = "?clarify",
        instruction = "Rewrite to remove ambiguity and improve clarity. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    SIMPLE(
        trigger = "?simple",
        instruction = "Rewrite using simple, everyday language. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    FLUENT(
        trigger = "?fluent",
        instruction = "Improve fluency and sentence flow while preserving meaning. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    SUMMARY(
        trigger = "?summary",
        instruction = "Summarize while preserving the key ideas. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    TLDR(
        trigger = "?tldr",
        instruction = "Summarize in one or two sentences. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    KEYPOINTS(
        trigger = "?keypoints",
        instruction = "Extract the main points as concise bullet points. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    BULLET(
        trigger = "?bullet",
        instruction = "Convert the content into clear bullet points. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    OUTLINE(
        trigger = "?outline",
        instruction = "Convert the content into a structured outline. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    ELI5(
        trigger = "?eli5",
        instruction = "Explain as if the reader has no prior knowledge. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    LOCALIZE(
        trigger = "?localize",
        instruction = "Adapt naturally for the target language and culture. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    COMPARE(
        trigger = "?compare",
        instruction = "Compare the options objectively in a concise table. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    PROSCONS(
        trigger = "?proscons",
        instruction = "List the advantages and disadvantages. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    FACTCHECK(
        trigger = "?factcheck",
        instruction = "Identify factual claims that may require verification without assuming they are false. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    CRITIQUE(
        trigger = "?critique",
        instruction = "Provide constructive feedback with practical improvements. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    BRAINSTORM(
        trigger = "?brainstorm",
        instruction = "Generate multiple creative ideas with brief explanations. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    TITLES(
        trigger = "?titles",
        instruction = "Generate compelling title options. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    HOOKS(
        trigger = "?hooks",
        instruction = "Generate engaging opening lines. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    CAPTION(
        trigger = "?caption",
        instruction = "Write an engaging social media caption. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    TWEET(
        trigger = "?tweet",
        instruction = "Rewrite as an X post within the character limit. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    LINKEDIN(
        trigger = "?linkedin",
        instruction = "Rewrite as a professional LinkedIn post. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    YOUTUBE(
        trigger = "?youtube",
        instruction = "Write an engaging YouTube description. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    COMMENT(
        trigger = "?comment",
        instruction = "Add clear comments to code without changing behavior. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    EXPLAIN(
        trigger = "?explain",
        instruction = "Explain the content or code step by step. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    DEBUG(
        trigger = "?debug",
        instruction = "Identify bugs, explain the cause, and provide a corrected version. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    BN(
        trigger = "?bn",
        instruction = "Translate the provided text from any source language into clear, natural, grammatically correct Bangla written in Bangla script. Preserve all original meaning, facts, proper names, numbers, tone, and context accurately without omitting or inventing details. Output ONLY the Bangla translation without any quotes, source text, or explanations."
    ),
    BL(
        trigger = "?bl",
        instruction = "Convert the provided text into accurate, natural Banglish (Bangla language written using the Latin alphabet). If the input is in Bangla script, transliterate it faithfully into natural phonetic Banglish; if the input is in English or any other language, translate it accurately into natural everyday Bangla first and write it in phonetic Banglish. Preserve all original meaning, facts, proper names, numbers, and tone without omitting or inventing details. Output ONLY the final text without quotes or explanations."
    ),
    FIX(
        trigger = "?fix",
        instruction = "Fix grammar, spelling, typos, and punctuation errors. Maintain the original sentence structure and tone as closely as possible without rewriting it completely. Output ONLY the final corrected text without quotes, introductions, or filler."
    ),
    IMP(
        trigger = "?imp",
        instruction = "Rewrite the text to significantly improve clarity, flow, coherence, and vocabulary. Elevate the writing to be smoother and more engaging while strictly preserving the original meaning and core tone. Output ONLY the final improved text without quotes, introductions, or filler."
    ),
    REPLY(
        trigger = "?reply",
        instruction = "Act as the user and generate a single, highly natural, context-appropriate reply to the provided message text. Keep it concise, engaging, and ready to send. Output ONLY the final reply text without quotes or conversational filler."
    ),
    HUMAN(
        trigger = "?human",
        instruction = "Rewrite the text to sound naturally human, casual, and authentic. Eliminate all robotic AI clichés, unnecessary filler phrases, and repetitive structures. Use natural contractions, vary sentence lengths, and use simple punctuation like commas or periods instead of em-dashes or semicolons. Maintain all core facts, names, and numbers. Output ONLY the final humanized text without quotes, introductions, or filler."
    ),
    EN(
        trigger = "?en",
        instruction = "Translate the provided text from any source language into high-quality, fluent, natural English. Accurately preserve the original meaning, facts, proper names, numbers, tone, and context. Adapt cultural nuances or idioms into natural English phrasing rather than stiff literal translations, without omitting or inventing details. Preserve any formatting or emojis. Output ONLY the final translated English text without any quotes, introductions, or conversational filler."
    ),
    TRANSLATE(
        trigger = "?translate",
        instruction = "Detect the source language of the provided text and produce an accurate, natural, idiomatic translation. If the text is in English, translate it into clear, natural Bangla in Bangla script; if the text is in any other language, translate it into fluent, natural English. Strictly preserve all original meaning, facts, proper names, numbers, tone, formatting, and nuance without omitting or inventing details. Output ONLY the final translated text without quotes, introductions, or explanations."
    ),
    ANS(
        trigger = "?ans",
        instruction = "Provide a clear, accurate, and concise answer to the provided question. Do not repeat the question. Keep the response natural and direct. Output ONLY the final answer text without any quotes, introductions, or conversational filler."
    ),
    SLGN(
        trigger = "?slgn",
        instruction = "Rewrite the text to sound like a natural chat message between friends. Use modern casual texting shorthand, abbreviations, and informal internet phrasing. Keep the tone completely relaxed and authentic. Output ONLY the final text without quotes or filler."
    ),
    SLANG(
        trigger = "?slang",
        instruction = "Rewrite the text to sound like a natural chat message between friends. Use modern casual texting shorthand, abbreviations, and informal internet phrasing. Keep the tone completely relaxed and authentic. Output ONLY the final text without quotes or filler."
    ),
    ROAST(
        trigger = "?roast",
        instruction = "Generate a sharp, witty, and deeply sarcastic comeback or roast responding to the provided text. Keep it lighthearted and safe for friendly banter, but highly clever and funny. Output ONLY the final roast text without quotes."
    ),
    FT(
        trigger = "?ft",
        instruction = "Act as the user and generate a natural, contextual reply to the provided message. Make the tone humorous, witty, and playfully flirty. Keep it lighthearted, confident, and engaging without being overly aggressive. Output ONLY the final reply text without any quotes, introductions, or conversational filler."
    ),
    OPT(
        trigger = "?opt",
        instruction = "Rewrite the provided text into a clear, concise, and highly effective AI prompt. Improve directness and precision without adding unnecessary length, complex frameworks, or extra fluff. Ensure the original intent is preserved but optimized for the best possible AI response. Output ONLY the final text without quotes, introductions, or filler."
    ),
    RED(
        trigger = "?red",
        instruction = "Rewrite the following text to sound exactly like an authentic, casual Reddit post or comment. Ditch formal formatting, standard capitalization, and perfect grammar. Use common internet shorthand (such as 'u', 'ur', 'yall', 'fr', 'lmao', 'abt', or 'rn'). Make the tone highly conversational, direct, and slightly blunt, writing exactly as someone would speak on a community forum. Keep the core meaning but translate it entirely into native Reddit vernacular."
    ),
    TABLE(
        trigger = "?table",
        instruction = "Organize the information into a markdown table. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested."
    ),
    STEPS(
        trigger = "?steps",
        instruction = "Convert the following content into a numbered step-by-step guide. Provide only the plain text of the numbered list as your final output, with zero conversational filler, introductory remarks, concluding notes, markdown syntax, or code fences."
    );

    companion object {
        private val DYNAMIC_LANG_REGEX = Regex("""^[a-zA-Z]{2,24}(?:[-_][a-zA-Z]{2,8})?$""")

        private val LANGUAGE_CODE_MAP: Map<String, String> = mapOf(
            "en" to "English",
            "bn" to "Bangla (in Bangla script)",
            "bn-bd" to "Bangla (in Bangla script)",
            "bn-in" to "Bangla (in Bangla script)",
            "bangla" to "Bangla (in Bangla script)",
            "bengali" to "Bangla (in Bangla script)",
            "es" to "Spanish",
            "fr" to "French",
            "de" to "German",
            "it" to "Italian",
            "pt" to "Portuguese",
            "pt-br" to "Brazilian Portuguese",
            "pt-pt" to "European Portuguese",
            "ru" to "Russian",
            "ar" to "Arabic",
            "hi" to "Hindi (in Devanagari script)",
            "ur" to "Urdu",
            "ja" to "Japanese",
            "jp" to "Japanese",
            "zh" to "Chinese (Simplified)",
            "zh-cn" to "Chinese (Simplified)",
            "zh-hans" to "Chinese (Simplified)",
            "zh-tw" to "Chinese (Traditional)",
            "zh-hant" to "Chinese (Traditional)",
            "ko" to "Korean",
            "kr" to "Korean",
            "tr" to "Turkish",
            "nl" to "Dutch",
            "sv" to "Swedish",
            "no" to "Norwegian",
            "da" to "Danish",
            "fi" to "Finnish",
            "pl" to "Polish",
            "cs" to "Czech",
            "uk" to "Ukrainian",
            "el" to "Greek",
            "he" to "Hebrew",
            "fa" to "Persian (Farsi)",
            "vi" to "Vietnamese",
            "th" to "Thai",
            "id" to "Indonesian",
            "ms" to "Malay",
            "tl" to "Filipino (Tagalog)",
            "ta" to "Tamil",
            "te" to "Telugu",
            "mr" to "Marathi",
            "gu" to "Gujarati",
            "pa" to "Punjabi",
            "ro" to "Romanian",
            "hu" to "Hungarian",
            "sw" to "Swahili"
        )

        private val triggerMap: Map<String, AiCommand> by lazy {
            val map = mutableMapOf<String, AiCommand>()
            for (entry in entries) {
                val lower = entry.trigger.lowercase()
                map[lower] = entry
                val noPrefix = lower.trimStart('?', '/')
                map[noPrefix] = entry
                map["/$noPrefix"] = entry
            }
            map
        }

        /**
         * Look up an [AiCommand] by its trigger string.
         * Case-insensitive, supports triggers with or without any symbol prefix (e.g. `?`, `/`, `!`, custom).
         */
        fun fromTrigger(trigger: String): AiCommand? {
            val clean = trigger.trim().lowercase()
            val stripped = clean.dropWhile { !it.isLetterOrDigit() }
            return triggerMap[clean]
                ?: triggerMap[clean.trimStart('?', '/')]
                ?: triggerMap[stripped]
                ?: triggerMap["?$stripped"]
        }

        /**
         * Resolve a dynamic translation trigger of the form `translate:<lang>` (with or without
         * a leading symbol prefix, e.g. `translate:es`, `?translate:fr`, `!translate:japanese`,
         * `translate:zh-tw`) into a [DynamicAiCommand] with a faithful target-language instruction (Item 15).
         *
         * Returns null when [bareTrigger] is not a valid `translate:<lang>` trigger.
         */
        fun resolveDynamicTranslationCommand(
            bareTrigger: String,
            activePrefix: String = "?"
        ): DynamicAiCommand? {
            val trimmed = bareTrigger.trim()
            if (trimmed.isEmpty()) return null
            val stripped = trimmed.dropWhile { !it.isLetterOrDigit() }
            val lower = stripped.lowercase()
            if (!lower.startsWith("translate:")) return null

            val rawLang = lower.substringAfter("translate:").trim()
            if (!DYNAMIC_LANG_REGEX.matches(rawLang)) return null

            val normalizedKey = rawLang.replace('_', '-')
            val targetLanguage = LANGUAGE_CODE_MAP[normalizedKey]
                ?: rawLang.split('-', '_')
                    .filter { it.isNotEmpty() }
                    .joinToString(" ") { part ->
                        part.replaceFirstChar { ch -> ch.uppercaseChar() }
                    }

            val instruction = "Translate the provided text from any source language into clear, natural, idiomatic $targetLanguage. " +
                "Strictly preserve the original meaning, facts, proper names, numbers, tone, formatting, and nuance without omitting or inventing details. " +
                "Output ONLY the final translated text in $targetLanguage without quotes, source text, introductions, or explanations."

            val prefix = activePrefix.trim().ifEmpty { "?" }
            return DynamicAiCommand(
                trigger = "${prefix}translate:$rawLang",
                instruction = instruction,
                targetLanguage = targetLanguage
            )
        }

        /**
         * Returns true iff [trigger] is a built-in or dynamic translation command
         * (`?bn`, `?bl`, `?en`, `?translate`, `?localize`, or `translate:<lang>`).
         */
        fun isTranslationTrigger(trigger: String): Boolean {
            if (resolveDynamicTranslationCommand(trigger) != null) return true
            return when (fromTrigger(trigger)) {
                BN, BL, EN, TRANSLATE, LOCALIZE -> true
                else -> false
            }
        }

        /**
         * Check if a trigger string corresponds to a known static or dynamic AI command.
         */
        fun isAiCommand(trigger: String): Boolean =
            fromTrigger(trigger) != null || resolveDynamicTranslationCommand(trigger) != null
    }
}

/**
 * Dynamically resolved AI command (e.g., `?translate:es`, `!translate:ja`) generated at runtime
 * for arbitrary language targets (Item 15).
 */
data class DynamicAiCommand(
    val trigger: String,
    val instruction: String,
    val targetLanguage: String
)
