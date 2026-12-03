package com.negi.survey

/** Test-only pairing; configuration is resolved before the model is initialized. */
internal enum class FixtureLanguage(val code: String, val displayName: String, val configAsset: String) {
    SWAHILI("sw", "Swahili", "survey_config_sw_10.yaml"),
    ENGLISH("en", "English", "survey_config10.yaml");

    companion object {
        fun resolve(configAsset: String?, language: String?): FixtureLanguage {
            val selected = if (configAsset == null) SWAHILI else
                entries.singleOrNull { it.configAsset == configAsset.trim() }
                    ?: error("Unsupported fixture configAsset: $configAsset")
            require(language == null || language.trim() == selected.code) {
                "FIXTURE_LANGUAGE must match configAsset (${selected.code})"
            }
            return selected
        }
    }
}
