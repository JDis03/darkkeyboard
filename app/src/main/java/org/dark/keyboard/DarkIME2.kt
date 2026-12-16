package org.dark.keyboard

import android.content.Intent
import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
import android.os.Bundle
import android.os.Handler
import android.os.Looper

import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.dark.keyboard.autocorrect.AutocorrectCommitter
import org.dark.keyboard.autocorrect.AutocorrectEngine
import org.dark.keyboard.autocorrect.AutocorrectUndoWindow
import org.dark.keyboard.autocorrect.PersonalDictionary
import org.dark.keyboard.autocorrect.WordDictionary
import org.dark.keyboard.suggestions.DictSuggestionEngine
import org.dark.keyboard.suggestions.FallbackSuggestionEngine
import org.dark.keyboard.suggestions.InputLearningController
import org.dark.keyboard.suggestions.SuggestionEngine
import org.dark.keyboard.suggestions.SuggestionTarget
import org.dark.keyboard.autofill.InlineAutofillController
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import org.dark.keyboard.util.FileLoggingTree
import org.dark.keyboard.util.DiagnosticLogging
import org.dark.keyboard.util.cursorPositionOrMinusOne
import org.dark.keyboard.util.deleteComposingLetter
import org.dark.keyboard.util.finishAutocorrect
import org.dark.keyboard.util.finishAutocorrectIfActive
import timber.log.Timber

/**
 * InputMethodService con sugerencias + autocorrección nivel 3.
 */
class DarkIME2 : InputMethodService() {
    
    private var keyboardView: SimpleKeyboardView? = null
    private var modifierStatusView: TextView? = null
    private var suggestionBarView: SuggestionBarView? = null
    private var inlineAutofillController: InlineAutofillController? = null
    private var clipboardPopup: ClipboardPopup? = null
    private var isSymbolsMode = false

    // Handler para limpiar sugerencias cuando el usuario deja de escribir
    private val mainHandler = Handler(Looper.getMainLooper())
    private val clearSuggestionsRunnable = Runnable {
        clearSuggestions()
    }
    private val CLEAR_DELAY_MS    = 3000L  // 3s sin escribir → limpiar
    private val DEBOUNCE_MS       = 50L    // esperar 50ms antes de inferir (optimizado para responsiveness)
    private val MIN_TEXT_LENGTH   = 2      // mínimo 2 chars antes de sugerir

    // Dispatcher single-thread para TFLite (evita race condition XNNPACK)
    private val inferDispatcher = Dispatchers.IO.limitedParallelism(1)

    // Job de inferencia activo — cancelar antes de lanzar uno nuevo
    private var suggestionJob: Job? = null

    // Tipo de slot para el que se calcularon las sugerencias VISIBLES:
    // true  = completado de la palabra en curso
    // false = predicción de próxima palabra
    // null  = no hay sugerencias en pantalla
    // Se usa para descartar un tap sobre una sugerencia que quedó obsoleta
    // (el texto cambió entre que se calculó y que el usuario la tocó).
    // Ver SuggestionTarget.isStale.
    private var suggestionsForCompletion: Boolean? = null
    private lateinit var prefs: SharedPreferences

    // Motor de sugerencias — TFLite si hay modelo, Fallback si no
    private lateinit var suggestionEngine: SuggestionEngine
    private val fallbackEngine = FallbackSuggestionEngine()
    private val inputLearning = InputLearningController()
    private val imeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // Motor de autocorrección nivel 3
    private lateinit var wordDict: WordDictionary
    private lateinit var personalDict: PersonalDictionary
    private lateinit var autocorrect: AutocorrectEngine
    
    // Suggestion-driven autocorrect state
    // Ventana de deshacer de la última autocorrección (ver AutocorrectUndoWindow).
    private val undoWindow = AutocorrectUndoWindow()
    private val sessionRejectedAutocorrectPairs: MutableSet<String> = mutableSetOf()
    
    // Current input profile (terminal, webview, standard, etc.)
    // @Volatile: leído desde coroutines en Main, escrito desde onStartInput()
    @Volatile
    private var profile: AppInputProfile.Profile = AppInputProfile.Profile(
        AppInputProfile.Mode.STANDARD, true, true, true, "default"
    )
    
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            "keyboard_layout", "show_number_row", "custom_layout_name" -> {
                Timber.i("Preference '$key' changed, reloading keyboard...")
                reloadKeyboard()
            }
            "keyboard_theme", "show_modifier_status" -> {
                Timber.i("Preference '$key' changed, applying...")
                applyTheme()
                updateModifierStatus(
                    keyboardView?.isShiftActive() ?: false,
                    keyboardView?.isCtrlActive() ?: false,
                    keyboardView?.isAltActive() ?: false,
                    keyboardView?.isFnActive() ?: false
                )
            }
            "autocorrect_enabled" -> {
                val newValue = prefs.getBoolean("autocorrect_enabled", false)
                Timber.i("Preference 'autocorrect_enabled' changed to: $newValue")
                autocorrect.isEnabled = newValue
                // Si se desactivó, limpiar cualquier composing activo
                if (!newValue) {
                    Timber.i("Autocorrect disabled - clearing active composing")
                    autocorrect.onFinishComposing()
                    currentInputConnection?.finishComposingText()
                }
            }
            "autocorrect_aggressiveness" -> {
                val level = prefs.getString("autocorrect_aggressiveness", "balanced") ?: "balanced"
                Timber.i("Preference 'autocorrect_aggressiveness' changed to: $level")
                applyAutocorrectAggressiveness(level)
            }
        }
    }
    

    
    private var diagnosticLogging: DiagnosticLogging? = null

    override fun onCreate() {
        super.onCreate()

        diagnosticLogging = DiagnosticLogging.install(this,
            applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
        fileLoggingTree = diagnosticLogging?.fileTree

        prefs = PreferenceManager.getDefaultSharedPreferences(this)
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        Timber.d("DarkIME2 onCreate")

        // Inicializar autocorrect + diccionario en background
        wordDict     = WordDictionary(this)
        personalDict = PersonalDictionary(this)
        autocorrect  = AutocorrectEngine(this, wordDict, personalDict)
        autocorrect.initialize()

        // Inicializar motor de sugerencias multi-idioma en background
        imeScope.launch(Dispatchers.IO) {
            val engine = DictSuggestionEngine(this@DarkIME2, personalDict)
            val savedLang = prefs.getString("suggestion_language", "es") ?: "es"
            engine.switchLanguage(savedLang)
            engine.initialize()
            suggestionEngine = engine
            // Compartir el mismo diccionario con autocorrect para eficiencia
            wordDict.load(savedLang)
            autocorrect.isTerminalApp = false
            
            // Apply autocorrect aggressiveness from settings
            val aggressiveness = prefs.getString("autocorrect_aggressiveness", "balanced") ?: "balanced"
            applyAutocorrectAggressiveness(aggressiveness)
            
            val label = DictSuggestionEngine.LANGUAGE_NAMES[savedLang] ?: savedLang.uppercase()
            launch(Dispatchers.Main) {
                suggestionBarView?.setLanguageLabel(label)
            }
            Timber.i("Suggestion engine: ${suggestionEngine.engineName}")
        }
    }
    
     override fun onStartInput(attribute: android.view.inputmethod.EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        inputLearning.startInput(attribute)
        inlineAutofillController?.clear()

        // Clasificar el campo actual y ajustar comportamiento
        profile = AppInputProfile.classify(attribute)
        isTerminalMode = profile.mode == AppInputProfile.Mode.TERMINAL
        // Seguridad: DIRECT cubre password/PIN/numérico/URI/email/etc. — nunca persistir
        // logs a disco mientras el campo activo pueda contener datos sensibles.
        fileLoggingTree?.sensitiveModeActive = profile.mode == AppInputProfile.Mode.DIRECT
        Timber.i("=== onStartInput() mode=${profile.mode} reason=${profile.reason} inputType=${attribute?.inputType} ===")

        // Autocorrect: reset ghost-composing + ajustar según perfil
        // Note: isEnabled is NOT overridden — it's the user's preference from Settings.
        autocorrect.isTerminalApp = isTerminalMode
        autocorrect.reset()
        terminalBuffer.clear()
        composingBroken = false
        composingFailCount = 0
        undoWindow.close()
        // Posición inicial que informa el editor (-1 si no la conoce).
        expectedSelStart = attribute?.initialSelStart ?: -1
        expectedSelEnd = attribute?.initialSelEnd ?: -1
        if (expectedSelStart < 0 || expectedSelEnd < 0) {
            expectedSelStart = -1
            expectedSelEnd = -1
        }
        // Un campo puede abrir con texto ya seleccionado (barra de direcciones). El
        // primer onUpdateSelection coincide con lo esperado y sale antes de detectar
        // la selección, así que se marca aquí.
        hasActiveSelection = expectedSelStart >= 0 && expectedSelStart != expectedSelEnd
        autocorrect.onEditorChanged(attribute)
        // AppInputProfile gana sobre onEditorChanged — browsers ignoran FLAG_NO_SUGGESTIONS del HTML
        autocorrect.overrideProfile(
            useComposing  = profile.useComposing,
            useAutocorrect = profile.useAutocorrect
        )

        keyboardView?.modifierState?.clearAll()
        mainHandler.removeCallbacks(clearSuggestionsRunnable)
        // Cancelar job de inferencia pendiente — el profile cambió, las sugerencias
        // de la app anterior ya no son válidas (race condition fix)
        suggestionJob?.cancel()
        clearSuggestions()

        if (!isSymbolsMode) {
            reloadKeyboard()
        }
        applyTheme()
    }

    companion object {

        private const val KEYCODE_DELETE = -5
        private const val KEYCODE_SHIFT = -1
        private const val KEYCODE_ENTER = 10

        // Teclas que no cierran la ventana de deshacer de la autocorrección:
        // solo cambian modificadores y no tocan el texto ni el cursor.
        private val UNDO_NEUTRAL_CODES = setOf(
            KEYCODE_SHIFT,
            Key.CODE_CTRL_LEFT,
            Key.CODE_ALT_LEFT,
            Key.CODE_FN,
            Key.CODE_CAPS_LOCK,
            Key.CODE_META_LEFT,
        )

        var fileLoggingTree: FileLoggingTree? = null
            private set

        // Packages conocidos de terminales SSH que necesitan bytes de control
        private val TERMINAL_PACKAGES = listOf(
            "com.darkssh.client",   // DarkSSH
            "org.connectbot",        // ConnectBot
            "com.sonelli.juicessh", // JuiceSSH
            "com.server.auditor.ssh.client", // Termius
            "com.blink.terminal",   // Blink
            "net.xnano.android.sshclient" // SSH Client
        )

        // Maps keyboard internal codes to KeyEvent codes for navigation/cursor keys.
        // Replaces 10+ identical switch cases with a single map dispatch.
        private val NAVIGATION_KEY_MAP = mapOf(
            Key.CODE_TAB to KeyEvent.KEYCODE_TAB,
            Key.CODE_ESCAPE to KeyEvent.KEYCODE_ESCAPE,
            Key.CODE_FORWARD_DEL to KeyEvent.KEYCODE_FORWARD_DEL,
            Key.CODE_HOME to KeyEvent.KEYCODE_MOVE_HOME,
            Key.CODE_END to KeyEvent.KEYCODE_MOVE_END,
            Key.CODE_PAGE_UP to KeyEvent.KEYCODE_PAGE_UP,
            Key.CODE_PAGE_DOWN to KeyEvent.KEYCODE_PAGE_DOWN,
            Key.CODE_DPAD_UP to KeyEvent.KEYCODE_DPAD_UP,
            Key.CODE_DPAD_DOWN to KeyEvent.KEYCODE_DPAD_DOWN,
            Key.CODE_DPAD_LEFT to KeyEvent.KEYCODE_DPAD_LEFT,
            Key.CODE_DPAD_RIGHT to KeyEvent.KEYCODE_DPAD_RIGHT,
        )
    }
    
    override fun onEvaluateFullscreenMode(): Boolean {
        val result = super.onEvaluateFullscreenMode()
        Timber.d("onEvaluateFullscreenMode() = $result")
        return false  // Force non-fullscreen mode
    }
    
    private var inputViewContainer: View? = null
    // true = app es terminal SSH (usa commitText para control chars)
    private var isTerminalMode = false

    // Shadow buffer para sugerencias en terminal SSH.
    // getTextBeforeCursor() devuelve "" en terminales — rastreamos manualmente.
    private val terminalBuffer = StringBuilder()
    
    // ── Modo "direct commit" (HeliBoard pattern) ──────────────────────────────
    // Si setComposingText() retorna false repetidamente, el campo no soporta
    // composing (ej: WebView, campos de búsqueda). Cambiamos a commit directo.
    private var composingBroken = false
    private var composingFailCount = 0
    private val maxComposingFails = 3
    
    // ── Cursor tracking (HeliBoard pattern) ───────────────────────────────────
    // expectedSelStart: posición esperada del cursor después de nuestras operaciones.
    // Si onUpdateSelection llega con este valor → es un update "belated" (nuestro).
    // Si llega con otro valor → el usuario movió el cursor externamente.
    // -1 = desconocido (se recalcula al inicio)
    private var expectedSelStart = -1
    private var expectedSelEnd = -1

    /**
     * Mueve el cursor esperado [delta] posiciones tras una operación nuestra.
     * Si la posición es desconocida (-1) la deja así: se recalcula en el próximo
     * onUpdateSelection. No usar getTextBeforeCursor(n).length: se recorta a n.
     */
    private fun advanceExpected(delta: Int) {
        if (expectedSelStart < 0 || expectedSelEnd < 0) {
            resetExpected()
            return
        }
        expectedSelStart = (expectedSelStart + delta).coerceAtLeast(0)
        expectedSelEnd = expectedSelStart
    }

    /** Cursor esperado tras un backspace simple: borra la selección o un carácter. */
    private fun expectAfterDeleteBackward() {
        if (expectedSelStart >= 0 && expectedSelEnd >= 0 && expectedSelStart != expectedSelEnd) {
            expectedSelStart = minOf(expectedSelStart, expectedSelEnd)
            expectedSelEnd = expectedSelStart
        } else {
            advanceExpected(-1)
        }
    }

    private fun resetExpected() {
        expectedSelStart = -1
        expectedSelEnd = -1
    }

    /**
     * Sincroniza el cursor esperado con el editor después de una operación nuestra:
     * la posición que informa el editor si se puede saber (Android 12+, ver
     * [cursorPositionOrMinusOne]) y, si no, [fallback] (la cuenta por deltas o -1).
     *
     * Solo después de commitText, setComposingText, finishComposingText o
     * deleteSurroundingText. Esas llamadas y la consulta son binder oneway al mismo
     * objeto, que se entregan en orden (IBinder.FLAG_ONEWAY), y la app las ejecuta en
     * orden en su hilo (RemoteInputConnectionImpl.dispatch). La documentación de
     * InputConnection además exige al editor responder de forma consistente con las
     * últimas ediciones.
     * NO después de sendKeyEvent: BaseInputConnection.sendKeyEvent lo pasa a
     * ViewRootImpl.dispatchKeyFromIme, que lo vuelve a encolar con
     * mHandler.sendMessage; una consulta enviada después se ejecuta antes que la
     * tecla y vería la posición anterior.
     */
    private inline fun syncExpected(
        ic: android.view.inputmethod.InputConnection,
        fallback: () -> Unit,
    ) {
        val pos = ic.cursorPositionOrMinusOne()
        if (pos >= 0) {
            expectedSelStart = pos
            expectedSelEnd = pos
        } else {
            fallback()
        }
    }

    // ── Selection safety ─────────────────────────────────────────────────────
    // true cuando el usuario tiene texto seleccionado (selStart != selEnd).
    // Detectado en onUpdateSelection, consumido en handleKey.
    private var hasActiveSelection = false
    
    override fun onCreateInputView(): View? {
        Timber.d("onCreateInputView")
        
        val layout = layoutInflater.inflate(R.layout.keyboard_view, null) as LinearLayout
        inputViewContainer = layout
        keyboardView = layout.findViewById(R.id.keyboard)
        modifierStatusView = layout.findViewById(R.id.modifier_status)
        suggestionBarView = layout.findViewById(R.id.suggestion_bar)

        val inlineScroll = layout.findViewById<View>(R.id.inline_suggestions_scroll)
        val inlineStrip = layout.findViewById<LinearLayout>(R.id.inline_suggestions_strip)
        inlineAutofillController = InlineAutofillController(
            normalSuggestionBar = suggestionBarView,
            inlineScrollView = inlineScroll,
            inlineContainer = inlineStrip
        )

        clipboardPopup = ClipboardPopup(this) { text ->
            undoWindow.close()
            val ic = currentInputConnection
            if (ic == null) {
                resetExpected()
            } else {
                ic.commitText(text, 1)
                syncExpected(ic) { resetExpected() }
            }
        }

        suggestionBarView?.listener = object : SuggestionBarView.Listener {
            override fun onSuggestionClick(text: String) {
                undoWindow.close()
                val learningAction = inputLearning.beginAction()
                val ic = currentInputConnection ?: return

                // ── Terminal SSH: getTextBeforeCursor="" y composing="" ──────
                // Usar terminalBuffer para saber qué borrar, backspaces reales para borrarlo.
                if (isTerminalMode && terminalBuffer.isNotEmpty()) {
                    val partial = terminalBuffer.toString()
                    val t = System.currentTimeMillis()
                    // Enviar N backspaces para borrar la palabra parcial tipada
                    repeat(partial.length) {
                        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL, 0))
                        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP,   KeyEvent.KEYCODE_DEL, 0))
                    }
                    terminalBuffer.clear()
                    ic.commitText(text, 1)  // sin espacio — en terminal el espacio lo pone el usuario
                    resetExpected()
                    
                    // Alimentar learning engine — en terminal no hay contexto previo (getTextBeforeCursor = "")
                    learnAcceptedSuggestion(learningAction, text) { "" }
                    
                    updateSuggestions()
                    return
                }

                // ── Apps normales ─────────────────────────────────────────────
                val composing = autocorrect.getComposing()
                val partial: String

                // Guard de obsolescencia: las sugerencias se calculan async
                // (debounce + inferencia), así que entre que el texto cambia y
                // llega el resultado nuevo, la barra sigue mostrando el
                // resultado del estado viejo. Aplicar un completado de palabra
                // donde ahora corresponde una próxima palabra (o al revés)
                // inserta el texto aparte de lo escrito. En ese caso se
                // descarta el tap y se resincroniza la barra.
                val textNow = ic.getTextBeforeCursor(50, 0)?.toString() ?: ""
                val partialNow = if (composing.isNotEmpty()) composing
                                 else SuggestionTarget.partialWordBefore(textNow)
                if (SuggestionTarget.isStale(suggestionsForCompletion, partialNow)) {
                    Timber.d("Sugerencia obsoleta descartada (slot cambió), resincronizando")
                    updateSuggestions()
                    return
                }

                if (composing.isNotEmpty()) {
                    // Reemplazar composing directamente — WebView-safe (no deleteSurroundingText)
                    ic.setComposingText(text, 1)
                    ic.finishAutocorrectIfActive(autocorrect)
                    ic.commitText(" ", 1)
                    syncExpected(ic) { resetExpected() }
                    learnAcceptedSuggestion(learningAction, text) {
                        ic.getTextBeforeCursor(50, 0)?.toString() ?: ""
                    }
                    updateSuggestions()
                    return
                } else {
                    // partialWordBefore trata CUALQUIER blanco como fin de
                    // palabra (espacio, \n, \t). La versión previa preguntaba
                    // solo por endsWith(" ") y después hacía trimEnd(), así que
                    // con el cursor tras un salto de línea tomaba la palabra de
                    // la línea anterior como "en curso" y deleteSurroundingText
                    // se comía el \n más parte de esa palabra.
                    partial = SuggestionTarget.partialWordBefore(textNow)
                    if (partial.isNotEmpty()) {
                        ic.deleteSurroundingText(partial.length, 0)
                    }
                }

                // Preservar case del usuario
                val toInsert = if (partial.isNotEmpty() && partial[0].isLowerCase() && text[0].isUpperCase()) {
                    text.replaceFirstChar { it.lowercase() }
                } else text

                ic.commitText("$toInsert ", 1)
                syncExpected(ic) { resetExpected() }

                // Aprender del usuario
                learnAcceptedSuggestion(learningAction, toInsert) {
                    ic.getTextBeforeCursor(50, 0)?.toString() ?: ""
                }

                updateSuggestions()
            }
            override fun onClipboardClick() {
                suggestionBarView?.let { clipboardPopup?.show(it) }
            }
            override fun onSettingsClick() {
                val intent = Intent(this@DarkIME2, SettingsActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            }
            override fun onLanguageClick() {
                val engine = suggestionEngine as? DictSuggestionEngine ?: return
                val next = engine.nextLanguage()
                imeScope.launch(Dispatchers.IO) {
                    engine.switchLanguage(next)
                    prefs.edit().putString("suggestion_language", next).apply()
                    val label = DictSuggestionEngine.LANGUAGE_NAMES[next] ?: next.uppercase()
                    launch(Dispatchers.Main) {
                        suggestionBarView?.setLanguageLabel(label)
                        clearSuggestions()
                    }
                }
            }
        }

        loadAndSetKeyboard()
        applyTheme()
        keyboardView?.onKeyListener = object : SimpleKeyboardView.OnKeyListener {
            override fun onKey(code: Int, shift: Boolean, ctrl: Boolean, alt: Boolean, fn: Boolean) {
                handleKey(code, shift, ctrl, alt, fn)
            }
            override fun onText(text: CharSequence) {
                undoWindow.close()
                // Arrow glyphs from dpad popups (▽→◁, △→▷) must move the cursor,
                // not insert the literal glyph into the text field.
                if (text.length == 1) {
                    val dpadCode = when (text[0]) {
                        '◁' -> Key.CODE_DPAD_LEFT
                        '▷' -> Key.CODE_DPAD_RIGHT
                        '▽' -> Key.CODE_DPAD_DOWN
                        '△' -> Key.CODE_DPAD_UP
                        else -> null
                    }
                    if (dpadCode != null) {
                        val ms = keyboardView?.modifierState
                        handleKey(
                            dpadCode,
                            ms?.isShiftActive() ?: false,
                            ms?.isCtrlActive() ?: false,
                            ms?.isAltActive() ?: false,
                            ms?.isFnActive() ?: false
                        )
                        return
                    }
                }
                val ic = currentInputConnection ?: return
                ic.commitText(text, 1)
                syncExpected(ic) { resetExpected() }
            }
        }

        observeModifierFlows()
        
        Timber.i("Keyboard created")
        
        return layout
    }
    
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        return inlineAutofillController?.createInlineSuggestionsRequest(this)
    }

    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        return inlineAutofillController?.handleInlineSuggestionsResponse(response) ?: false
    }

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        // Let Android handle insets automatically
        Timber.d("onComputeInsets: contentTop=${outInsets.contentTopInsets}, visibleTop=${outInsets.visibleTopInsets}")
    }
    
    private fun handleKey(code: Int, shift: Boolean, ctrl: Boolean, alt: Boolean, fn: Boolean) {
        if (inlineAutofillController?.isShowingInlineSuggestions() == true) {
            inlineAutofillController?.clear()
        }
        // Cualquier tecla que no sea backspace ni un modificador cierra la ventana
        // de deshacer: solo el backspace inmediato a la corrección la deshace.
        if (code != KEYCODE_DELETE && code !in UNDO_NEUTRAL_CODES) {
            undoWindow.close()
        }
        val learningAction = inputLearning.beginAction()
        val ic = currentInputConnection ?: return

        var metaState = 0
        if (shift) metaState = metaState or KeyEvent.META_SHIFT_ON
        if (ctrl) metaState = metaState or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        if (alt) metaState = metaState or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON

        when (code) {

            // ── Backspace ─────────────────────────────────────────────────
            KEYCODE_DELETE -> {
                if (isTerminalMode && terminalBuffer.isNotEmpty()) {
                    terminalBuffer.deleteCharAt(terminalBuffer.length - 1)
                }
                
                // Deshacer la autocorrección del espacio: solo el primer backspace
                // justo después, sin Ctrl, sin selección y con el cursor donde quedó.
                // Ctrl+Backspace cierra la ventana y borra la palabra.
                val undoRecord = if (ctrl || !undoWindow.isOpen) {
                    undoWindow.close()
                    null
                } else {
                    undoWindow.consumeForBackspace(
                        hasSelection = hasActiveSelection,
                        cursorNow = ic.cursorPositionOrMinusOne(),
                    )
                }
                if (undoRecord != null) {
                    if (AutocorrectCommitter.undo(ic, undoRecord)) {
                        autocorrect.onFinishComposing()
                        syncExpected(ic) { advanceExpected(undoRecord.original.length - undoRecord.inserted.length) }
                        sessionRejectedAutocorrectPairs.add("${undoRecord.original}→${undoRecord.corrected}")
                        Timber.i("Autocorrect undo: (${undoRecord.corrected.length} chars) → (${undoRecord.original.length} chars)")
                        updateSuggestions()
                        return
                    }
                    // El texto antes del cursor ya no es la corrección: backspace normal.
                    Timber.w("Autocorrect undo skipped: text before cursor changed")
                }
                
                if (ctrl) {
                    ic.finishAutocorrect(autocorrect)
                    deleteWord(ic)
                    syncExpected(ic) { resetExpected() }
                } else if (!autocorrect.isEnabled) {
                    // Autocorrect OFF: simple backspace
                    sendSimpleKeyEvent(KeyEvent.KEYCODE_DEL)
                    // Sin syncExpected: el KeyEvent se procesa de forma asíncrona en la
                    // app y una consulta ahora vería la posición previa al borrado.
                    expectAfterDeleteBackward()
                    updateSuggestions()
                } else {
                    // La palabra antes de este backspace, para borrar su única letra.
                    val composingBeforeBackspace = autocorrect.getComposing()
                    when (val result = autocorrect.onBackspace()) {
                        is AutocorrectEngine.BackspaceResult.UndoCorrection -> {
                            val r = result.record
                            val textBeforeUndo = ic.getTextBeforeCursor(100, 0)?.toString() ?: ""
                            
                            // La palabra corregida + espacio están al final de textBefore
                            // Ej: "calcetines " corregido → undo borra "calcetines" y pone "calcet"
                            val suffix = "${r.corrected} "
                            if (textBeforeUndo.endsWith(suffix)) {
                                ic.beginBatchEdit()
                                
                                // Verificar que deleteSurroundingText realmente borra todo
                                // (fix para bug "oosea" - deleteSurroundingText miente en WebView)
                                // Borrar palabra + espacio (cursor está después del espacio)
                                ic.deleteSurroundingText(r.corrected.length + 1, 0)
                                
                                val textAfterDelete = ic.getTextBeforeCursor(100, 0)?.toString() ?: ""
                                val actuallyDeleted = textBeforeUndo.length - textAfterDelete.length
                                val expectedToDelete = r.corrected.length + 1  // palabra + espacio
                                
                                if (actuallyDeleted == expectedToDelete) {
                                    // Éxito: borró completamente
                                    val ok = ic.setComposingText(r.original, 1)
                                    if (ok) {
                                        autocorrect.restoreComposing(r.original)
                                        expectedSelStart = ic.getTextBeforeCursor(1000, 0)?.length 
                                            ?: expectedSelStart
                                        Timber.i("Undo: (${r.corrected.length} chars) → (${r.original.length} chars) (deleted ${actuallyDeleted} chars)")
                                    } else {
                                        Timber.w("Undo setComposingText failed, word may be duplicated")
                                    }
                                } else {
                                    // Falló: deleteSurroundingText no borró todo
                                    Timber.w("Undo deleteSurroundingText failed: expected ${expectedToDelete} but deleted ${actuallyDeleted}")
                                    Timber.w("  textBefore length: ${textBeforeUndo.length}")
                                    Timber.w("  textAfter length: ${textAfterDelete.length}")
                                    
                                    // Fallback: intentar setComposingText sobre lo que quedó
                                    // Puede quedar "oosea" pero al menos está en composing y usuario puede corregir
                                    val ok = ic.setComposingText(r.original, 1)
                                    if (ok) {
                                        autocorrect.restoreComposing(r.original)
                                        Timber.w("Undo fallback: composed (${r.original.length} chars) over remaining text")
                                    }
                                }
                                
                                ic.endBatchEdit()
                            } else {
                                ic.finishAutocorrect(autocorrect)
                                sendSimpleKeyEvent(KeyEvent.KEYCODE_DEL)
                            }
                        }
                        is AutocorrectEngine.BackspaceResult.UpdateComposing -> {
                            if (result.remaining.isEmpty()) {
                                // Borrar la única letra en composición. Antes solo se
                                // llamaba a finishComposingText, que la confirmaba en
                                // vez de borrarla: hacían falta dos backspaces.
                                if (ic.deleteComposingLetter(autocorrect, composingBeforeBackspace)) {
                                    syncExpected(ic) { advanceExpected(-1) }
                                } else {
                                    // Lo de antes del cursor no es esa letra (o hay una
                                    // selección): backspace normal, como en el resto.
                                    sendSimpleKeyEvent(KeyEvent.KEYCODE_DEL)
                                    // Sin syncExpected: el KeyEvent es asíncrono.
                                    expectAfterDeleteBackward()
                                }
                            } else {
                                val ok = ic.setComposingText(result.remaining, 1)
                                if (!ok) {
                                    Timber.w("Backspace setComposingText failed, resetting")
                                    ic.finishAutocorrect(autocorrect)
                                    syncExpected(ic) { resetExpected() }
                                } else {
                                    syncExpected(ic) { advanceExpected(-1) }
                                }
                            }
                        }
                        AutocorrectEngine.BackspaceResult.Normal -> {
                            sendSimpleKeyEvent(KeyEvent.KEYCODE_DEL)
                            // Sin syncExpected: el KeyEvent es asíncrono (ver arriba).
                            expectAfterDeleteBackward()
                        }
                    }
                }
            }

            // ══════════════════════════════════════════════════════════════
            // SPACE HANDLER — Suggestion-driven autocorrect (Gboard pattern)
            // ══════════════════════════════════════════════════════════════
            ' '.code -> {
                // Autocorrect OFF: just insert space
                if (!autocorrect.isEnabled) {
                    ic.commitText(" ", 1)
                    syncExpected(ic) { advanceExpected(1) }
                    updateSuggestions()
                    return
                }
                
                val textBefore = ic.getTextBeforeCursor(100, 0)?.toString() ?: ""
                val composing = autocorrect.getComposing()
                
                // NEW: Suggestion-driven autocorrect (guards handle length check)
                if (composing.isNotEmpty() && ::suggestionEngine.isInitialized) {
                    val candidate = suggestionEngine.getAutoCorrectionCandidate(composing, textBefore)
                    val pairKey = "$composing→${candidate.suggestion}"
                    
                    if (candidate.shouldAutoCorrect && !sessionRejectedAutocorrectPairs.contains(pairKey)) {
                        // Patrón Gboard: siempre finishComposing antes de cualquier reemplazo
                        autocorrect.onFinishComposing()

                        // Reemplazo con operaciones relativas al cursor, verificando
                        // que lo que hay antes del cursor es la palabra escrita.
                        // Antes se calculaba la posición absoluta con el largo de
                        // getTextBeforeCursor(1000), que se recorta a 1000 caracteres:
                        // en textos largos replaceText corregía otro tramo del texto.
                        val applied = AutocorrectCommitter.applyCorrection(ic, composing, candidate.suggestion)
                        if (!applied) {
                            Timber.w("Autocorrect: text before cursor doesn't match composing, skipping")
                            ic.commitText(" ", 1)
                            syncExpected(ic) { advanceExpected(1) }
                            updateSuggestions()
                            return
                        }

                        val delta = candidate.suggestion.length + 1 - composing.length
                        // El ancla solo sale del editor (Android 12+). La cuenta por
                        // deltas es una estimación: si el editor filtra o cambia el
                        // texto, un ancla errónea podría dejar la ventana abierta tras
                        // un movimiento del usuario. Sin ancla (-1), la ventana toma
                        // el primer aviso sin composing.
                        val anchor = ic.cursorPositionOrMinusOne()
                        if (anchor >= 0) {
                            expectedSelStart = anchor
                            expectedSelEnd = anchor
                        } else {
                            advanceExpected(delta)
                        }
                        undoWindow.open(
                            original = composing,
                            corrected = candidate.suggestion,
                            anchor = anchor,
                        )

                        learnAcceptedSuggestion(learningAction, candidate.suggestion) {
                            textBefore.trimEnd().removeSuffix(composing).trimEnd()
                        }

                        Timber.i("Autocorrect: (${composing.length} chars) → (${candidate.suggestion.length} chars) (confidence=${candidate.confidence})")
                        updateSuggestions()
                        return
                    }
                }
                
                // No correction applied — commit space normally
                ic.finishAutocorrect(autocorrect)
                ic.commitText(" ", 1)
                syncExpected(ic) { advanceExpected(1) }
                updateSuggestions()
            }

            // ── Teclas que finalizan composing ────────────────────────────
            KEYCODE_SHIFT -> { }
            Key.CODE_CTRL_LEFT -> { }
            Key.CODE_ALT_LEFT -> { }
            Key.CODE_MODE_CHANGE -> {
                ic.finishAutocorrect(autocorrect)
                switchLayout()
            }
            KEYCODE_ENTER -> {
                ic.finishAutocorrect(autocorrect)
                terminalBuffer.clear()
                learnFromCurrentText(learningAction)
                sendModifiedKeyDownUp(KeyEvent.KEYCODE_ENTER, shift, ctrl, alt, fn)
                // Enter puede insertar una línea, enviar o ser un atajo: lo dirá onUpdateSelection.
                resetExpected()
                // Tras un salto de línea no hay palabra en curso: las
                // sugerencias de la línea anterior ya no aplican. Sin esto
                // quedaban visibles (Enter no llamaba a updateSuggestions) y
                // tocarlas operaba sobre el texto de la línea de arriba.
                mainHandler.removeCallbacks(clearSuggestionsRunnable)
                clearSuggestions()
            }
            in NAVIGATION_KEY_MAP -> {
                // Navigation/cursor keys: finish composing, then dispatch the key event.
                // Map dispatch avoids 10+ identical cases.
                ic.finishAutocorrect(autocorrect)
                sendModifiedKeyDownUp(NAVIGATION_KEY_MAP.getValue(code), shift, ctrl, alt, fn)
                // Puede mover el cursor o seleccionar (Shift+flecha): lo dirá onUpdateSelection.
                resetExpected()
            }
            Key.CODE_CLOSE -> { requestHideSelf(0) }
            Key.CODE_SWITCH_INPUT -> {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                imm.showInputMethodPicker()
            }
            in SimpleKeyboardView.KEYCODE_FKEY_F1..SimpleKeyboardView.KEYCODE_FKEY_F12 -> {
                ic.finishAutocorrect(autocorrect)
                val fKeyNumber = SimpleKeyboardView.KEYCODE_FKEY_F1 - code + 1
                sendModifiedKeyDownUp(KeyEvent.KEYCODE_F1 + (fKeyNumber - 1), shift, ctrl, alt, fn)
                resetExpected()
            }

            // ── Caracteres ────────────────────────────────────────────────
            else -> {
                if (code > 0 && code < 127) {
                    if (isTerminalMode && ctrl && !alt && shift && code == 'v'.code) {
                        val clip = (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                            .primaryClip?.getItemAt(0)?.text?.toString()
                        if (!clip.isNullOrEmpty()) ic.commitText(clip, 1)
                        terminalBuffer.clear()
                        resetExpected()
                    } else if (ctrl && !alt && !shift && code in 'a'.code..'z'.code && isTerminalMode) {
                        val ctrlByte = (code - 'a'.code + 1).toChar().toString()
                        ic.commitText(ctrlByte, 1)
                        terminalBuffer.clear()
                        resetExpected()
                    } else if (ctrl || alt) {
                        ic.finishAutocorrect(autocorrect)
                        val keycode = ModifiedKeyCodeMapper.fromAscii(code)
                        if (keycode == null) {
                            // Todavía no existe un keycode seguro para este
                            // símbolo; mantener el comportamiento previo en
                            // vez de inventar un atajo equivocado.
                            var char = code.toChar().toString()
                            if (shift && code in 'a'.code..'z'.code) char = char.uppercase()
                            ic.commitText(char, 1)
                            syncExpected(ic) { resetExpected() }
                            return
                        }
                        sendModifiedKeyDownUp(keycode, shift, ctrl, alt, fn)
                        // Atajo (deshacer, seleccionar todo, cortar...): no suponer posición.
                        resetExpected()
                    } else {
                        // ══════════════════════════════════════════════════════════
                        // LETTER HANDLER — HeliBoard/Gboard pattern (simplified)
                        // ══════════════════════════════════════════════════════════
                        val c = code.toChar()
                        if (c.isLetter()) {
                            var char = c.toString()
                            if (shift) char = char.uppercase()

                            // Selection active? Commit directly, reset state
                            if (hasActiveSelection) {
                                hasActiveSelection = false
                                ic.finishAutocorrect(autocorrect)
                                ic.commitText(char, 1)
                                syncExpected(ic) { resetExpected() }
                                Timber.d("Selection replaced with 1 char")
                                updateSuggestions()
                                return
                            }

                            // Auto-capitalización
                            val textBefore = ic.getTextBeforeCursor(100, 0)?.toString() ?: ""
                            if (!shift && autocorrect.shouldCapitalizeNext(textBefore)) {
                                char = char.uppercase()
                            }
                            
                            // Terminal mode: direct commit, track in shadow buffer
                            if (isTerminalMode) {
                                ic.commitText(char, 1)
                                terminalBuffer.append(char)
                                syncExpected(ic) { advanceExpected(1) }
                                updateSuggestions()
                                return
                            }
                            
                            // Autocorrect disabled? Direct commit (no composing/underline)
                            // Suggestions still work via textBeforeCursor
                            if (!autocorrect.isEnabled) {
                                ic.commitText(char, 1)
                                syncExpected(ic) { advanceExpected(1) }
                                updateSuggestions()
                                return
                            }
                            
                            
                            // Composing broken (IC doesn't support it)? Direct commit
                            if (composingBroken) {
                                ic.commitText(char, 1)
                                syncExpected(ic) { advanceExpected(1) }
                                updateSuggestions()
                                return
                            }
                            
                            // ── HeliBoard pattern: add to composing, update IC ──────
                            val composing = autocorrect.onCharacter(char[0])
                            when (composing) {
                                is AutocorrectEngine.CharResult.UpdateComposing -> {
                                    val ok = ic.setComposingText(composing.composing, 1)
                                    if (!ok) {
                                        composingFailCount++
                                        Timber.w("setComposingText failed ($composingFailCount/$maxComposingFails)")
                                        if (composingFailCount >= maxComposingFails) {
                                            composingBroken = true
                                            Timber.w("Composing broken — switching to direct commit")
                                            ic.finishAutocorrect(autocorrect)
                                            ic.commitText(char, 1)
                                        }
                                        syncExpected(ic) { resetExpected() }
                                    } else {
                                        composingFailCount = 0
                                        syncExpected(ic) { advanceExpected(1) }
                                    }
                                }
                                is AutocorrectEngine.CharResult.CommitDirect -> {
                                    ic.commitText(composing.char, 1)
                                    syncExpected(ic) { advanceExpected(composing.char.length) }
                                }
                            }
                        } else {
                            // Puntuación — finaliza composing
                            // Get composingWord BEFORE autocorrect.onFinishComposing() (which clears it).
                            val composingWord = autocorrect.getComposing()
                            val char = c.toString()

                            // Delegate to testable handler. This ensures the exact
                            // sequence of InputConnection calls is verified by tests.
                            PunctuationHandler.commit(
                                ic = ic,
                                punctuationChar = char,
                                composingWord = composingWord,
                                useComposing = profile.useComposing,
                                isTerminalMode = isTerminalMode,
                            )

                            // Clear autocorrect state AFTER commit (matches old behavior,
                            // and the handler doesn't know about our autocorrect instance).
                            autocorrect.onFinishComposing()

                            // Cursor math: finishComposingText no mueve el cursor (la palabra
                            // ya estaba en el campo). commitText avanza lo que inserta: el
                            // carácter, más la palabra solo en el caso sin composing del IC.
                            val committedWord = composingWord.isNotEmpty() && !profile.useComposing
                            syncExpected(ic) { advanceExpected((if (committedWord) composingWord.length else 0) + char.length) }
                            if (isTerminalMode) terminalBuffer.clear()
                        }
                        updateSuggestions()
                    }
                }
            }
        }
    }

    private fun sendModifiedKeyDownUp(key: Int, shift: Boolean, ctrl: Boolean, alt: Boolean, fn: Boolean) {
        val ic = currentInputConnection ?: return
        val eventTime = System.currentTimeMillis()

        val meta = buildMetaState(shift, ctrl, alt, fn)

        try {
            sendModifierDown(ic, eventTime, shift, KeyEvent.KEYCODE_SHIFT_LEFT)
            sendModifierDown(ic, eventTime, ctrl, KeyEvent.KEYCODE_CTRL_LEFT)
            sendModifierDown(ic, eventTime, alt, KeyEvent.KEYCODE_ALT_LEFT)

            ic.sendKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, key, 0, meta))
            ic.sendKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, key, 0, meta))

            sendModifierUp(ic, eventTime, alt, KeyEvent.KEYCODE_ALT_LEFT)
            sendModifierUp(ic, eventTime, ctrl, KeyEvent.KEYCODE_CTRL_LEFT)
            sendModifierUp(ic, eventTime, shift, KeyEvent.KEYCODE_SHIFT_LEFT)
        } catch (e: Exception) {
            Timber.w(e, "sendModifiedKeyDownUp failed")
        }
    }

    private fun sendSimpleKeyEvent(key: Int) {
        val ic = currentInputConnection ?: return
        try {
            val now = System.currentTimeMillis()
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, key, 0, 0))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, key, 0, 0))
        } catch (e: Exception) {
            Timber.w(e, "sendSimpleKeyEvent failed")
        }
    }

    private fun sendModifierDown(ic: android.view.inputmethod.InputConnection, eventTime: Long, active: Boolean, keycode: Int) {
        if (!active) return
        try {
            ic.sendKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, keycode, 0, 0))
        } catch (e: Exception) {
            Timber.w(e, "sendModifierDown failed")
        }
    }

    private fun sendModifierUp(ic: android.view.inputmethod.InputConnection, eventTime: Long, active: Boolean, keycode: Int) {
        if (!active) return
        try {
            ic.sendKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, keycode, 0, 0))
        } catch (e: Exception) {
            Timber.w(e, "sendModifierUp failed")
        }
    }

    private fun buildMetaState(shift: Boolean, ctrl: Boolean, alt: Boolean, fn: Boolean): Int {
        var m = 0
        if (shift) m = m or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        if (ctrl) m = m or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        if (alt) m = m or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        return m
    }
    
    private fun deleteWord(ic: android.view.inputmethod.InputConnection) {
        // Delete word to the left of cursor
        val textBeforeCursor = ic.getTextBeforeCursor(100, 0) ?: return
        var deleteCount = 0
        var foundNonSpace = false
        
        for (i in textBeforeCursor.length - 1 downTo 0) {
            val c = textBeforeCursor[i]
            if (c.isWhitespace()) {
                if (foundNonSpace) break
            } else {
                foundNonSpace = true
            }
            deleteCount++
        }
        
        if (deleteCount > 0) {
            ic.deleteSurroundingText(deleteCount, 0)
        }
    }
    
    private fun switchLayout() {
        isSymbolsMode = !isSymbolsMode
        loadAndSetKeyboard()
        Timber.i("Switched layout to ${if (isSymbolsMode) "symbols" else "alphabet"}")
    }
    
    private fun updateModifierStatus(shift: Boolean, ctrl: Boolean, alt: Boolean, fn: Boolean) {
        val statusParts = mutableListOf<String>()
        if (ctrl) statusParts.add("Ctrl")
        if (shift) statusParts.add("Shift")
        if (alt) statusParts.add("Alt")
        if (fn) statusParts.add("Fn")
        
        val showStatus = prefs.getBoolean("show_modifier_status", true)
        if (statusParts.isNotEmpty() && showStatus) {
            modifierStatusView?.text = "[ ${statusParts.joinToString(" + ")} ]"
            modifierStatusView?.visibility = View.VISIBLE
            Timber.i("Modifiers active: ${statusParts.joinToString(" + ")}")
        } else {
            modifierStatusView?.visibility = View.GONE
        }
    }
    
    private fun getLayoutResourceId(): Int {
        val layout = prefs.getString("keyboard_layout", "pc")
        val resourceId = when (layout) {
            "pc" -> R.xml.kbd_pc
            "compact" -> R.xml.kbd_compact
            else -> R.xml.kbd_pc  // Default to QWERTY Standard
        }
        Timber.d("Layout: preference='$layout', resolved to ${if (resourceId == R.xml.kbd_pc) "kbd_pc" else "kbd_compact"}")
        return resourceId
    }

    private fun applyTheme() {
        val themeName = prefs.getString("keyboard_theme", "Dark (Default)") ?: "Dark (Default)"
        val theme = KeyboardTheme.fromName(themeName)
        keyboardView?.keyboardTheme = theme
        Timber.i("Applied theme: $themeName")
    }

    private fun observeModifierFlows() {
        val view = keyboardView ?: return
        imeScope.launch {
            combine(view.modifierState.shift, view.modifierState.ctrl, view.modifierState.alt, view.modifierState.fn)
            { s, c, a, f -> updateModifierStatus(s, c, a, f) }.collect { }
        }
    }

    private fun learnAcceptedSuggestion(
        action: InputLearningController.Action,
        suggestion: String,
        readContext: () -> String
    ) {
        if (!::suggestionEngine.isInitialized) return
        action.onSuggestionAccepted(suggestionEngine, suggestion, readContext)
    }

    private fun learnFromCurrentText(action: InputLearningController.Action) {
        if (!::suggestionEngine.isInitialized) return
        val engine = suggestionEngine
        val request = action.captureText {
            currentInputConnection?.getTextBeforeCursor(200, 0)?.toString()
        } ?: return
        imeScope.launch(Dispatchers.IO) {
            request.learn(engine)
        }
    }

    override fun onFinishInput() {
        undoWindow.close()
        inlineAutofillController?.clear()
        inputLearning.finishInput()
        currentInputConnection?.finishComposingText()
        autocorrect.reset()
        super.onFinishInput()
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int,
        newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)

        // Antes de cualquier filtro: el eco de la corrección confirma la ventana de
        // deshacer y cualquier movimiento del usuario la cierra.
        undoWindow.onSelectionUpdate(oldSelStart, newSelStart, newSelEnd, candidatesEnd)
        
        // ── Selection safety (RC1 fix) ────────────────────────────────────────
        // Detectar si el usuario tiene texto seleccionado (selStart != selEnd).
        // En ese caso NO se debe iniciar composing — setComposingText reemplazaría la selección.
        // Va antes del filtro de "update esperado": ahora el cursor esperado suele
        // coincidir con el editor (p. ej. tras borrar una selección con backspace) y
        // ese filtro dejaba hasActiveSelection sin actualizar.
        val newHasSelection = (newSelStart != newSelEnd)
        if (newHasSelection != hasActiveSelection) {
            hasActiveSelection = newHasSelection
            if (hasActiveSelection) {
                Timber.d("Selection active: [$newSelStart, $newSelEnd] — finishing composing")
                autocorrect.onFinishComposing()
                currentInputConnection?.finishComposingText()
            }
        }

        // HeliBoard algorithm — isBelatedExpectedUpdate
        // Si el nuevo cursor coincide con nuestro expected → es un update generado
        // por nuestras propias operaciones (setComposingText, etc.). Ignorar.
        if (expectedSelStart == newSelStart && expectedSelEnd == newSelEnd) {
            return
        }

        // Si nuestro expected coincide con los old values Y new es diferente,
        // el usuario movió el cursor externamente → reset
        if (expectedSelStart == oldSelStart && expectedSelEnd == oldSelEnd
            && (oldSelStart != newSelStart || oldSelEnd != newSelEnd)) {
            Timber.d("External cursor move: $oldSelStart → $newSelStart, resetting composing")
            // Terminar el composing en ambos lados. Antes solo se limpiaba el motor y el
            // editor conservaba la palabra como composing: la letra siguiente la reemplazaba.
            currentInputConnection?.finishAutocorrectIfActive(autocorrect)
            autocorrect.onFinishComposing()
            expectedSelStart = newSelStart
            expectedSelEnd = newSelEnd
            updateSuggestions()
            return
        }
        
        // Si nuestro expected está entre old y new (update intermedio de Android).
        // Con expected desconocido (-1) no hay nada con qué comparar: sincronizar.
        val betweenOldAndExpected = expectedSelStart >= 0 && expectedSelEnd >= 0 &&
            (newSelStart - oldSelStart) * (expectedSelStart - newSelStart) >= 0 &&
            (newSelEnd - oldSelEnd) * (expectedSelEnd - newSelEnd) >= 0
        
        if (newSelStart == newSelEnd && betweenOldAndExpected) {
            // Belated update → ignorar
            return
        }
        
        // Update no reconocido → recalcular expected
        expectedSelStart = newSelStart
        expectedSelEnd = newSelEnd
        autocorrect.onCursorMoved(newSelStart)
        updateSuggestions()
    }

    /**
     * Limpia la barra de sugerencias Y el estado asociado.
     *
     * Siempre usar esto en vez de suggestionBarView?.clearSuggestions() suelto:
     * si se limpia la barra sin resetear suggestionsForCompletion, el guard de
     * obsolescencia queda comparando contra un estado que ya no está en pantalla.
     */
    private fun clearSuggestions() {
        suggestionsForCompletion = null
        suggestionBarView?.clearSuggestions()
    }

    private fun updateSuggestions() {
        if (!::suggestionEngine.isInitialized) return
        val ic = currentInputConnection ?: return

        // Guard clause: si el perfil desactiva sugerencias, limpiar y salir.
        // Cancela cualquier job en vuelo para evitar race condition.
        if (!profile.useSuggestions) {
            suggestionJob?.cancel()
            clearSuggestions()
            return
        }

        // En terminal SSH: getTextBeforeCursor devuelve "" — usar shadow buffer
        val text = if (isTerminalMode && terminalBuffer.isNotEmpty()) {
            terminalBuffer.toString()
        } else {
            ic.getTextBeforeCursor(100, 0)?.toString() ?: return
        }

        // Limpiar si texto muy corto o vacío
        val trimmed = text.trim()
        if (trimmed.length < MIN_TEXT_LENGTH) {
            mainHandler.removeCallbacks(clearSuggestionsRunnable)
            clearSuggestions()
            return
        }

        // Tipo de slot para el que se van a calcular ESTAS sugerencias.
        // Se captura ANTES de lanzar el job async: cuando el resultado llegue,
        // el texto puede haber cambiado, y necesitamos saber a qué estado
        // correspondían para poder detectar que quedaron obsoletas.
        val forCompletion = SuggestionTarget.partialWordBefore(text).isNotEmpty()

        // Resetear timer de auto-limpieza
        mainHandler.removeCallbacks(clearSuggestionsRunnable)
        mainHandler.postDelayed(clearSuggestionsRunnable, CLEAR_DELAY_MS)

        // Cancelar job anterior — el delay() es suspension point, se cancela inmediatamente
        suggestionJob?.cancel()
        suggestionJob = imeScope.launch {
            // Debounce: esperar antes de inferir (evita inferir en cada tecla)
            delay(DEBOUNCE_MS)
            if (!isActive || !profile.useSuggestions) return@launch

            // Inferir en dispatcher single-thread (evita XNNPACK race condition)
            val results = withContext(inferDispatcher) {
                suggestionEngine.getSuggestions(text)
            }
            if (!isActive || !profile.useSuggestions) return@launch

            // La barra se sincroniza SIEMPRE con el resultado, incluso vacío.
            //
            // Antes solo se actualizaba si results.isNotEmpty(), así que con 0
            // resultados quedaban en pantalla las sugerencias del estado
            // ANTERIOR. Eso es lo que producía el bug reportado: al apretar
            // espacio, la predicción de próxima palabra suele venir vacía
            // (los bigramas arrancan vacíos para un usuario nuevo), la barra
            // seguía mostrando el completado de la palabra ya terminada, y
            // tocarlo lo insertaba aparte de lo escrito ("hol" → "hol hola").
            if (results.isNotEmpty()) {
                suggestionsForCompletion = forCompletion
                suggestionBarView?.setSuggestions(results)
            } else {
                clearSuggestions()
            }
        }
    }

    override fun onDestroy() {
        inputLearning.finishInput()
        // Clear listeners to prevent memory leaks
        suggestionBarView?.listener = null
        keyboardView?.onKeyListener = null
        
        // Clear handler callbacks
        mainHandler.removeCallbacks(clearSuggestionsRunnable)
        
        // Cancel pending suggestion job — evita que arranque una nueva
        // inferencia mientras nos estamos destruyendo.
        suggestionJob?.cancel()

        // Save and close suggestion engine.
        //
        // Seguridad/estabilidad: suggestionEngine.close() cierra el TFLite
        // Interpreter nativo. Si eso corriera mientras una inferencia sigue
        // en marcha en inferDispatcher, es undefined behavior nativo (puede
        // crashear el proceso) — cancelar suggestionJob NO interrumpe una
        // llamada nativa bloqueante (interp.run()) ya en curso, la
        // cancelación de coroutines es cooperativa, no preemptiva.
        // inferDispatcher es de un solo hilo (limitedParallelism(1)):
        // encolar el close() ahí mismo con runBlocking garantiza que espera
        // su turno DETRÁS de cualquier inferencia ya en marcha (FIFO de un
        // solo hilo) antes de ejecutarse, sin necesitar un mutex explícito.
        // runBlocking bloquea brevemente el hilo que llama a onDestroy
        // (normalmente el main thread) — aceptable en un teardown de ciclo
        // de vida; withTimeoutOrNull acota ese bloqueo por si algo se
        // colgara (nunca debería pasar con este modelo, es una red de
        // seguridad, no el mecanismo principal).
        if (::suggestionEngine.isInitialized) {
            (suggestionEngine as? DictSuggestionEngine)?.savePersistedData()
            runBlocking(inferDispatcher) {
                withTimeoutOrNull(2_000L) {
                    suggestionEngine.close()
                }
            }
        }

        // Cancel remaining coroutines (after the blocking close above).
        imeScope.cancel()

        // Unregister preference listener
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        
        inlineAutofillController?.clear()
        inlineAutofillController = null

        diagnosticLogging?.close()
        diagnosticLogging = null
        fileLoggingTree = null
        
        super.onDestroy()
    }
    
    private fun reloadKeyboard() {
        if (keyboardView != null) {
            loadAndSetKeyboard()
            applyTheme()
            Timber.i("Keyboard reloaded")
        }
    }

    private fun loadAndSetKeyboard() {
        val dm = resources.displayMetrics
        val showNumberRow = prefs.getBoolean("show_number_row", true)
        val layoutName = prefs.getString("custom_layout_name", null)

        val keyboard = if (!isSymbolsMode && layoutName != null) {
            loadCustomOrFallback(layoutName, dm.widthPixels, dm.heightPixels, showNumberRow)
        } else {
            val layoutId = if (isSymbolsMode) {
                R.xml.kbd_symbols_simple
            } else {
                getLayoutResourceId()
            }
            SimpleKeyboard.fromXml(this, layoutId, dm.widthPixels, dm.heightPixels, showNumberRow)
        }
        keyboardView?.setKeyboard(keyboard)
    }

    private fun loadCustomOrFallback(
        name: String,
        screenWidth: Int,
        screenHeight: Int,
        showNumberRow: Boolean
    ): SimpleKeyboard {
        val fallbackId = getLayoutResourceId()
        val inputStream = XmlKeyboardStorage.openInputStream(this, name)
        return if (inputStream != null) {
            try {
                Timber.i("Loading custom layout: $name")
                SimpleKeyboard.fromXml(this, inputStream, screenWidth, screenHeight, showNumberRow)
                    .also { inputStream.close() }
            } catch (e: Exception) {
                Timber.e(e, "Custom layout failed, using built-in")
                try { inputStream.close() } catch (_: Exception) {}
                SimpleKeyboard.fromXml(this, fallbackId, screenWidth, screenHeight, showNumberRow)
            }
        } else {
            Timber.w("Custom layout '$name' not found, using built-in")
            SimpleKeyboard.fromXml(this, fallbackId, screenWidth, screenHeight, showNumberRow)
        }
    }

    private fun applyAutocorrectAggressiveness(level: String) {
        val engine = suggestionEngine
        if (engine !is DictSuggestionEngine) {
            Timber.w("Cannot apply aggressiveness: engine is not DictSuggestionEngine")
            return
        }
        
        when (level) {
            "conservative" -> {
                engine.autocorrectScoreRatio = DictSuggestionEngine.AUTOCORRECT_SCORE_RATIO_CONSERVATIVE
                engine.autocorrectMaxEdit = DictSuggestionEngine.AUTOCORRECT_MAX_EDIT_CONSERVATIVE
                Timber.i("Autocorrect aggressiveness: CONSERVATIVE (ratio=5.0, maxEdit=1)")
            }
            "balanced" -> {
                engine.autocorrectScoreRatio = DictSuggestionEngine.AUTOCORRECT_SCORE_RATIO_BALANCED
                engine.autocorrectMaxEdit = DictSuggestionEngine.AUTOCORRECT_MAX_EDIT_BALANCED
                Timber.i("Autocorrect aggressiveness: BALANCED (ratio=3.0, maxEdit=2)")
            }
            "aggressive" -> {
                engine.autocorrectScoreRatio = DictSuggestionEngine.AUTOCORRECT_SCORE_RATIO_AGGRESSIVE
                engine.autocorrectMaxEdit = DictSuggestionEngine.AUTOCORRECT_MAX_EDIT_AGGRESSIVE
                Timber.i("Autocorrect aggressiveness: AGGRESSIVE (ratio=2.0, maxEdit=3)")
            }
            else -> {
                Timber.w("Unknown aggressiveness level: $level, using balanced")
                engine.autocorrectScoreRatio = DictSuggestionEngine.AUTOCORRECT_SCORE_RATIO_BALANCED
                engine.autocorrectMaxEdit = DictSuggestionEngine.AUTOCORRECT_MAX_EDIT_BALANCED
            }
        }
    }
}
