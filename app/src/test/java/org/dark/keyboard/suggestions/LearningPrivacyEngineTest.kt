package org.dark.keyboard.suggestions

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class LearningPrivacyEngineTest {
    private lateinit var context: Context
    private lateinit var engines: List<SuggestionEngine>
    private val secret = "zzcredencialprivada"
    private val normal = "zzaprendizajenormal"

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("dict_engine_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        engines = listOf(DictSuggestionEngine(context), FallbackSuggestionEngine(), SpanishDictEngine(context))
        engines.forEach { it.initialize() }
    }

    @After fun tearDown() {
        engines.forEach { it.close() }
    }

    @Test fun `raw and accepted learning reject password permission in every engine`() {
        val session = LearningSession.fromEditor(editor(password = true))
        engines.forEach { engine ->
            engine.learnFromText(secret, session)
            engine.onSuggestionAccepted(secret, secret, session)
            assertNotLearned(engine, secret)
        }
    }

    @Test fun `private editor flag protects every engine entry point`() {
        val session = LearningSession.fromEditor(editor(noPersonalization = true))
        engines.forEach { engine ->
            engine.learnFromText(secret, session)
            engine.onSuggestionAccepted(secret, secret, session)
            assertNotLearned(engine, secret)
        }
    }

    @Test fun `revoked permission cannot update any engine directly`() {
        val session = LearningSession.fromEditor(editor())
        session.revoke()
        engines.forEach { engine ->
            engine.learnFromText(secret, session)
            engine.onSuggestionAccepted(secret, secret, session)
            assertNotLearned(engine, secret)
        }
    }

    @Test fun `normal learning still supplies out of corpus completions in every engine`() {
        val session = LearningSession.fromEditor(editor())
        engines.forEach { engine ->
            engine.learnFromText(normal, session)
            assertTrue(engine.engineName, engine.getSuggestions(normal.dropLast(3), 20).contains(normal))
        }
    }

    @Test fun `permitted acceptance still learns through nested engine guards`() {
        val session = LearningSession.fromEditor(editor())
        engines.forEach { engine ->
            session.ifAllowed { engine.onSuggestionAccepted(normal, normal, session) }
            assertTrue(engine.engineName, engine.getSuggestions(normal.dropLast(3), 20).contains(normal))
        }
    }

    @Test fun `blocked learning does not erase already permitted history`() {
        val allowed = LearningSession.fromEditor(editor())
        val blocked = LearningSession.fromEditor(editor(password = true))
        engines.forEach { engine ->
            engine.learnFromText(normal, allowed)
            engine.learnFromText(secret, blocked)
            assertTrue(engine.engineName, engine.getSuggestions(normal.dropLast(3), 20).contains(normal))
            assertNotLearned(engine, secret)
        }
    }

    @Test fun `password Enter cannot persist or reappear after dictionary engine reload`() {
        val engine = engines.first() as DictSuggestionEngine
        val controller = InputLearningController()
        controller.startInput(editor())
        requireNotNull(controller.beginAction().captureText { "zzcontextonormal $normal" }).learn(engine)
        controller.startInput(editor(password = true))
        assertNull(controller.beginAction().captureText { fail("Must not read password context"); secret })
        controller.beginAction().onSuggestionAccepted(engine, secret) { fail("Must not read password context"); secret }
        engine.learnFromText("zzcontextoprivado $secret", LearningSession.fromEditor(editor(password = true)))
        engine.savePersistedData()

        val prefs = context.getSharedPreferences("dict_engine_prefs", Context.MODE_PRIVATE)
        val words = prefs.getString("uf_es", "").orEmpty()
        val bigrams = prefs.getString("bg_es", "").orEmpty()
        assertTrue(words.contains(normal))
        assertTrue(bigrams.contains("zzcontextonormal|$normal:"))
        assertFalse(words.contains(secret))
        assertFalse(words.contains("zzcontextoprivado"))
        assertFalse(bigrams.contains(secret))
        assertFalse(bigrams.contains("zzcontextoprivado"))

        val reloaded = DictSuggestionEngine(context)
        try {
            reloaded.initialize()
            assertTrue(reloaded.getSuggestions(normal.dropLast(3), 20).contains(normal))
            assertNotLearned(reloaded, secret)
        } finally {
            reloaded.close()
        }
    }

    @Test fun `denied or revoked calls cannot increment existing persisted frequencies or bigrams`() {
        val allowed = LearningSession.fromEditor(editor())
        val engine = engines.first() as DictSuggestionEngine
        val fallback = engines[1] as FallbackSuggestionEngine
        val text = "zzcontextonormal $normal"
        engine.learnFromText(text, allowed)
        fallback.learnFromText(text, allowed)
        engine.savePersistedData()
        val prefs = context.getSharedPreferences("dict_engine_prefs", Context.MODE_PRIVATE)
        val wordsBefore = prefs.getString("uf_es", "")
        val bigramsBefore = prefs.getString("bg_es", "")
        val fallbackBefore = fallback.serializeFrequency()

        val revoked = LearningSession.fromEditor(editor()).also { it.revoke() }
        for (permission in listOf(LearningSession.fromEditor(editor(password = true)), revoked)) {
            engine.learnFromText(text, permission)
            engine.onSuggestionAccepted(normal, "zzcontextonormal", permission)
            fallback.learnFromText(text, permission)
            fallback.onSuggestionAccepted(normal, "zzcontextonormal", permission)
        }
        engine.savePersistedData()
        assertEquals(wordsBefore, prefs.getString("uf_es", ""))
        assertEquals(bigramsBefore, prefs.getString("bg_es", ""))
        assertEquals(fallbackBefore, fallback.serializeFrequency())
    }

    private fun assertNotLearned(engine: SuggestionEngine, word: String) {
        assertFalse(engine.engineName, engine.getSuggestions(word.dropLast(3), 20).contains(word))
        if (engine is FallbackSuggestionEngine) assertFalse(engine.serializeFrequency().contains(word))
    }

    private fun editor(password: Boolean = false, noPersonalization: Boolean = false) = EditorInfo().apply {
        packageName = "com.example.notes"
        inputType = InputType.TYPE_CLASS_TEXT or
            if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_NORMAL
        imeOptions = if (noPersonalization) EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else 0
    }
}
