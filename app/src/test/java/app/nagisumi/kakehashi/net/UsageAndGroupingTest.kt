package app.nagisumi.kakehashi.net

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageTrackerTest {
    @Test fun `records requests tokens and percentiles per target`() {
        val tracker = UsageTracker()
        repeat(20) { i ->
            tracker.record(
                "openrouter", "a/model", success = i != 0, latencyMs = (i + 1) * 100L,
                usage = TokenUsage(10, 5, 15),
            )
        }
        tracker.record("openrouter", "b/model", success = true, latencyMs = 50)
        val stats = tracker.snapshot()
        assertEquals(2, stats.size)
        val a = stats.first { it.model == "a/model" }
        assertEquals(20L, a.requests)
        assertEquals(19L, a.successes)
        assertEquals(1L, a.failures)
        assertEquals(200L, a.promptTokens)
        assertEquals(100L, a.completionTokens)
        assertEquals(300L, a.totalTokens)
        assertEquals(1000L, a.p50Ms) // nearest-rank: 10th of 100..2000
        assertEquals(1900L, a.p95Ms) // 19th of 20
    }

    @Test fun `latency samples are capped`() {
        val tracker = UsageTracker()
        repeat(UsageTracker.MAX_SAMPLES + 50) {
            tracker.record("p", "m", success = true, latencyMs = it.toLong())
        }
        assertEquals(UsageTracker.MAX_SAMPLES, tracker.snapshot().single().latencySamplesMs.size)
    }

    @Test fun `json round trip`() {
        val tracker = UsageTracker()
        tracker.record("p", "m", success = true, latencyMs = 123, usage = TokenUsage(1, 2, 3))
        val restored = UsageTracker.fromJson(tracker.toJson()).snapshot().single()
        assertEquals("p", restored.providerId)
        assertEquals(3L, restored.totalTokens)
        assertEquals(listOf(123L), restored.latencySamplesMs)
        assertTrue(UsageTracker.fromJson("not json").snapshot().isEmpty())
        assertTrue(UsageTracker.fromJson(null).snapshot().isEmpty())
    }

    @Test fun `usage parser reads openai anthropic and responses shapes`() {
        val openAi = UsageParser.parse(
            JSONObject("""{"usage":{"prompt_tokens":11,"completion_tokens":7,"total_tokens":18}}"""),
        )!!
        assertEquals(11L, openAi.promptTokens)
        assertEquals(18L, openAi.totalTokens)

        val anthropic = UsageParser.parse(
            JSONObject("""{"usage":{"input_tokens":20,"output_tokens":4}}"""),
        )!!
        assertEquals(20L, anthropic.promptTokens)
        assertEquals(4L, anthropic.completionTokens)
        assertEquals(24L, anthropic.totalTokens)

        assertNull(UsageParser.parse(JSONObject("""{"choices":[]}""")))
        assertNull(UsageParser.parse(JSONObject("""{"usage":{}}""")))
    }
}

class ModelGroupingTest {
    private fun models(vararg ids: String) = ids.map { ModelInfo(it) }

    @Test fun `groups by prefix with favourites first`() {
        val rows = ModelGrouping.rows(
            models("openrouter/a", "nvidia/b", "openrouter/c", "plain-model"),
            favourites = setOf("nvidia/b"),
        )
        val headers = rows.filterIsInstance<ModelPickerRow.Header>()
        assertEquals(
            listOf(ModelGrouping.FAVOURITES_TITLE, "nvidia/", "openrouter/", ModelGrouping.NO_PREFIX_TITLE),
            headers.map { it.title },
        )
        assertEquals(listOf(1, 1, 2, 1), headers.map { it.count })
        // The favourite appears in its group too; the list stays complete.
        val modelRows = rows.filterIsInstance<ModelPickerRow.Model>()
        assertEquals(5, modelRows.size)
        assertEquals(2, modelRows.count { it.info.id == "nvidia/b" && it.favourite })
    }

    @Test fun `filter applies across groups and drops empty groups`() {
        val rows = ModelGrouping.rows(
            models("openrouter/alpha", "nvidia/beta", "openrouter/gamma"),
            favourites = emptySet(),
            query = "ALPHA",
        )
        assertEquals(
            listOf("openrouter/"),
            rows.filterIsInstance<ModelPickerRow.Header>().map { it.title },
        )
        assertEquals(
            listOf("openrouter/alpha"),
            rows.filterIsInstance<ModelPickerRow.Model>().map { it.info.id },
        )
    }

    @Test fun `six thousand ids group in one pass`() {
        val many = (0 until 6_000).map { ModelInfo("prefix${it % 60}/model-$it") }
        val rows = ModelGrouping.rows(many, favourites = setOf("prefix1/model-1"), query = "model-599")
        // Filtered: only ids containing model-599 (599, 5990..5999) survive.
        val modelRows = rows.filterIsInstance<ModelPickerRow.Model>()
        assertTrue(modelRows.isNotEmpty())
        assertTrue(modelRows.all { "model-599" in it.info.id })
        val all = ModelGrouping.rows(many, favourites = emptySet())
        assertEquals(6_000, all.filterIsInstance<ModelPickerRow.Model>().size)
        assertEquals(60, all.filterIsInstance<ModelPickerRow.Header>().size)
    }

    @Test fun `prefix extraction`() {
        assertEquals("openrouter/", ModelGrouping.prefixOf("openrouter/openai/gpt-4o"))
        assertEquals(ModelGrouping.NO_PREFIX_TITLE, ModelGrouping.prefixOf("gpt-4o"))
        assertEquals(ModelGrouping.NO_PREFIX_TITLE, ModelGrouping.prefixOf("/leading"))
    }
}
