// app/src/main/java/com/swiftslate/data/network/AiCommand.kt
package com.swiftslate.data.network

/**
 * Defines the set of recognized AI trigger commands and their corresponding
 * system prompt instructions sent to the LLM.
 *
 * Each command transforms the [payload text] (the text preceding the trigger)
 * according to a specific instruction. The system prompt enforces strict output
 * constraints to prevent chatty responses, markdown wrappers, or preambles.
 *
 * Usage: The AccessibilityService regex engine extracts the trigger (e.g., "?fix"),
 * looks it up here, and passes the matching [AiCommand] to [AiProviderClient].
 */
enum class AiCommand(
    val trigger: String,
    val instruction: String
) {
    FIX(
        trigger = "?fix",
        instruction = "Fix all grammar, spelling, and punctuation errors in the following text. Preserve the original meaning, tone, and style exactly. Do not add or remove sentences."
    ),
    FORMAL(
        trigger = "?formal",
        instruction = "Rewrite the following text in a formal, professional tone suitable for business communication. Preserve the original meaning and all key details."
    ),
    CASUAL(
        trigger = "?casual",
        instruction = "Rewrite the following text in a casual, friendly, conversational tone. Preserve the original meaning and all key details."
    ),
    SHORTEN(
        trigger = "?shorten",
        instruction = "Condense the following text to be significantly shorter while preserving the core meaning and all essential details. Remove filler words and redundant phrases."
    ),
    EXPAND(
        trigger = "?expand",
        instruction = "Expand the following text with more detail, context, and elaboration while maintaining the same tone and meaning. Do not introduce new topics."
    ),
    REPLY(
        trigger = "?reply",
        instruction = "Generate a thoughtful, contextually appropriate reply to the following message. Match the tone of the original message."
    ),
    TRANSLATE_EN(
        trigger = "?en",
        instruction = "Translate the following text into English. If it is already in English, return it unchanged."
    ),
    TRANSLATE_ES(
        trigger = "?es",
        instruction = "Translate the following text into Spanish."
    ),
    TRANSLATE_FR(
        trigger = "?fr",
        instruction = "Translate the following text into French."
    ),
    TRANSLATE_DE(
        trigger = "?de",
        instruction = "Translate the following text into German."
    ),
    TRANSLATE_ZH(
        trigger = "?zh",
        instruction = "Translate the following text into Simplified Chinese."
    ),
    TRANSLATE_AR(
        trigger = "?ar",
        instruction = "Translate the following text into Arabic."
    ),
    TRANSLATE_BN(
        trigger = "?bn",
        instruction = "Translate the following text into Bengali."
    ),
    SUMMARIZE(
        trigger = "?sum",
        instruction = "Summarize the following text in a few concise bullet points capturing the key information."
    ),
    BULLET(
        trigger = "?bullet",
        instruction = "Reformat the following text as clean bullet points. Each bullet should capture one distinct point."
    );

    companion object {
        private val triggerMap: Map<String, AiCommand> by lazy {
            entries.associateBy { it.trigger.lowercase() }
        }

        /**
         * Look up an [AiCommand] by its trigger string.
         * Case-insensitive. Returns null if the trigger is not a recognized AI command.
         */
        fun fromTrigger(trigger: String): AiCommand? =
            triggerMap[trigger.lowercase()]

        /**
         * Check if a trigger string corresponds to a known AI command.
         */
        fun isAiCommand(trigger: String): Boolean =
            triggerMap.containsKey(trigger.lowercase())
    }
}
