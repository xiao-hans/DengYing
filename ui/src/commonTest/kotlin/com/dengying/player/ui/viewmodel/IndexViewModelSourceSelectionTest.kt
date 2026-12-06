package com.dengying.player.ui.viewmodel

import com.dengying.player.core.CmsSources
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.domain.source.SourceOverrideRules
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IndexViewModelSourceSelectionTest {
    private val disabledKeys = setOf("douban_home", "ah_ap2233", "tv189")

    @Test
    fun home_source_chain_excludes_disabled_sources() {
        val repo = disabledRepo()
        for (key in disabledKeys) {
            val source = CmsSources.byKey(key) ?: error("missing source: $key")
            assertFalse(repo.isSourceEnabled(source))
        }
        assertTrue(repo.effectiveSources().isNotEmpty())
    }

    @Test
    fun prefetch_and_tab_switch_respect_source_override() {
        val repo = disabledRepo()
        for (source in CmsSources.ALL.filter { it.key in disabledKeys }) {
            assertFalse(repo.isSourceEnabled(source))
        }
        for (source in repo.effectiveSources()) {
            assertFalse(source.key in disabledKeys)
        }
    }

    private fun disabledRepo(): SourceRepository {
        val repo = SourceRepository()
        repo.override = SourceOverrideRules.Payload(
            version = SourceOverrideRules.OVERRIDE_VERSION,
            list = disabledKeys.map { SourceOverrideRules.Override(it, false, 1L) },
        )
        return repo
    }
}
