// app/src/main/java/com/abirhasanakib/rephraz/engine/ModelPickerOrderer.kt
package com.abirhasanakib.rephraz.engine

/**
 * Deterministic, evidence-based model picker ordering (Item 14).
 *
 * Scoring tiers (lower tier appears higher in the picker; original provider catalog order
 * is preserved within every tier so consecutive opens produce an identical sequence while
 * underlying state is unchanged):
 *
 * - Tier 0: Currently selected model (always first).
 * - Tier 1: Provider's starter default (`gemini-3.5-flash-lite` / `allam-2-7b` / `gpt-4.1-mini`),
 *   ONLY when not already selected AND healthy (not dead/retired and not quota-exhausted today).
 *   Custom OpenAI-compatible endpoints have `starterDefaultId = null`, skipping Tier 1.
 * - Tier 2: Proven working for THIS key — at least one successful request recorded
 *   (`health.totalSuccesses > 0 || quota.successCount > 0`) AND healthy (not dead/retired,
 *   not quota-exhausted today, and no recent hard failure).
 * - Tier 3: Untested / neutral models (no evidence either way).
 * - Tier 4: Known dead for this key (404 / `MODEL_GONE`, `NO_CREDITS`, `UNSUPPORTED_MODEL_TYPE`,
 *   or present in `unavailableModelsForKey`) or with today's quota exhausted (`isExhausted` /
 *   `QUOTA_OVER`). A recent hard failure (such as 404) always outranks old usage.
 *
 * Never hides or removes any model: every input model remains present and selectable.
 */
object ModelPickerOrderer {

    private val HARD_DEAD_OR_EXHAUSTED_FAILURES = setOf(
        ModelFailureKind.MODEL_GONE,
        ModelFailureKind.QUOTA_OVER,
        ModelFailureKind.NO_CREDITS,
        ModelFailureKind.UNSUPPORTED_MODEL_TYPE
    )

    fun orderModels(
        models: List<ModelDescriptor>,
        selectedModelId: String?,
        starterDefaultId: String?,
        quotaByModel: Map<String, ModelQuotaInfo> = emptyMap(),
        unavailableModelsForKey: Set<String> = emptySet(),
        healthByModel: Map<String, ModelHealthStats> = emptyMap()
    ): List<ModelDescriptor> {
        if (models.size <= 1) return models

        val normSelected = selectedModelId
            ?.let { ModelCatalog.normalizeModelId(it) }
            ?.takeIf { it.isNotEmpty() }
        val normStarter = starterDefaultId
            ?.let { ModelCatalog.normalizeModelId(it) }
            ?.takeIf { it.isNotEmpty() }
        val normUnavailable = unavailableModelsForKey
            .map { ModelCatalog.normalizeModelId(it) }
            .filter { it.isNotEmpty() }
            .toSet()

        fun isDeadOrExhausted(normId: String): Boolean {
            if (normId in normUnavailable) return true
            val quota = quotaByModel[normId]
            if (quota != null) {
                if (quota.isExhausted) return true
                if (quota.lastFailureKind in HARD_DEAD_OR_EXHAUSTED_FAILURES) return true
            }
            return false
        }

        fun isProvenWorking(normId: String): Boolean {
            if (isDeadOrExhausted(normId)) return false
            val quotaSuccess = (quotaByModel[normId]?.successCount ?: 0) > 0
            val healthSuccess = (healthByModel[normId]?.totalSuccesses ?: 0) > 0
            return quotaSuccess || healthSuccess
        }

        fun tierOf(descriptor: ModelDescriptor): Int {
            val normId = ModelCatalog.normalizeModelId(descriptor.id)
            if (normSelected != null && normId.equals(normSelected, ignoreCase = true)) {
                return 0
            }
            val deadOrExhausted = isDeadOrExhausted(normId)
            if (normStarter != null &&
                normId.equals(normStarter, ignoreCase = true) &&
                !deadOrExhausted
            ) {
                return 1
            }
            if (deadOrExhausted) {
                return 4
            }
            if (isProvenWorking(normId)) {
                return 2
            }
            return 3
        }

        return models
            .withIndex()
            .sortedWith(compareBy<IndexedValue<ModelDescriptor>>({ tierOf(it.value) }, { it.index }))
            .map { it.value }
    }
}
