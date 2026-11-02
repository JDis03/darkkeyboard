package org.dark.keyboard

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.FrameLayout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration
import timber.log.Timber

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21, 33], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class SimpleKeyboardViewTouchTest {
    private lateinit var activity: ActivityController<Activity>
    private lateinit var root: FrameLayout
    private lateinit var view: SimpleKeyboardView
    private val codes = mutableListOf<Int>()
    private val texts = mutableListOf<String>()
    private val shifts = mutableListOf<Boolean>()
    private var downTime = 0L
    private var eventTime = 0L

    private val a = key('a', 0)
    private val b = key('b', 120)
    private val c = key('c', 240)
    private val delete = key('⌫', 360, Key.CODE_DELETE, repeatable = true)
    private val accent = key('x', 480).copy(popupCharacters = "áé")
    private val shift = key('⇧', 600, Key.CODE_SHIFT).copy(isModifier = true, isSticky = true)

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup()
        root = FrameLayout(activity.get())
        activity.get().setContentView(root)
        view = SimpleKeyboardView(activity.get())
        root.addView(view, FrameLayout.LayoutParams(720, 400))
        view.setKeyboard(keyboard(a, b, c, delete, accent, shift))
        view.layout(0, 0, 720, 400)
        view.onKeyListener = object : SimpleKeyboardView.OnKeyListener {
            override fun onKey(code: Int, shift: Boolean, ctrl: Boolean, alt: Boolean, fn: Boolean) {
                codes += code
                shifts += shift
            }

            override fun onText(text: CharSequence) {
                texts += text.toString()
            }
        }
        downTime = SystemClock.uptimeMillis()
        eventTime = downTime
    }

    @After
    fun tearDown() {
        activity.pause().stop().destroy()
    }

    @Test
    fun `single finger tap still emits once`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, a)))
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, a)))
        assertEquals(listOf('a'.code), codes)
    }

    @Test
    fun `touch hit testing overlaps and key dispatch emit no typing logs at source`() {
        val messages = mutableListOf<String>()
        val collector = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                messages += message
            }
        }
        // Deliberately collect ALL levels, independent of the installed sinks' filters.
        Timber.plant(collector)
        try {
            view.setKeyboard(keyboard(a, b.copy(x = a.x), key('⇥', 240, Key.CODE_TAB)))
            send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, a)))
            send(MotionEvent.ACTION_MOVE, pointers = arrayOf(at(7, a)))
            send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, a)))
            val tab = key('⇥', 240, Key.CODE_TAB)
            send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, tab)))
            send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, tab)))
            assertEquals(listOf('a'.code, Key.CODE_TAB), codes)
            assertTrue("Typing must not log even with unfiltered sinks: $messages", messages.isEmpty())
        } finally {
            Timber.uproot(collector)
        }
    }

    @Test
    fun `overlapping thumbs both emit when first finger lifts first`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, a)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, a), at(19, b))
        send(MotionEvent.ACTION_POINTER_UP, 0, at(7, a), at(19, b))
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(19, b)))
        assertEquals(listOf('a'.code, 'b'.code), codes)
    }

    @Test
    fun `reverse release preserves contact order without duplicate on final up`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, a)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, a), at(19, b))
        send(MotionEvent.ACTION_POINTER_UP, 1, at(7, a), at(19, b))
        assertEquals(listOf('a'.code, 'b'.code), codes)
        send(MotionEvent.ACTION_MOVE, pointers = arrayOf(at(7, c)))
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, c)))
        assertEquals(listOf('a'.code, 'b'.code), codes)
    }

    @Test
    fun `moves use pointer ids when indices reorder`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, a)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, a), at(19, b))
        send(MotionEvent.ACTION_MOVE, pointers = arrayOf(at(19, b), at(7, c)))
        send(MotionEvent.ACTION_POINTER_UP, 1, at(19, b), at(7, c))
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(19, b)))
        assertEquals(listOf('c'.code, 'b'.code), codes)
    }

    @Test
    fun `two contacts on same key are separate taps`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, a)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, a), at(19, a))
        send(MotionEvent.ACTION_POINTER_UP, 1, at(7, a), at(19, a))
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, a)))
        assertEquals(listOf('a'.code, 'a'.code), codes)
    }

    @Test
    fun `third contact and reused pointer id do not lose or repeat keys`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, a)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, a), at(19, b))
        send(MotionEvent.ACTION_POINTER_DOWN, 2, at(7, a), at(19, b), at(23, c))
        send(MotionEvent.ACTION_POINTER_UP, 1, at(7, a), at(19, b), at(23, c))
        send(MotionEvent.ACTION_POINTER_UP, 0, at(7, a), at(23, c))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(23, c), at(7, a))
        send(MotionEvent.ACTION_POINTER_UP, 0, at(23, c), at(7, a))
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, a)))
        assertEquals(listOf('a'.code, 'b'.code, 'c'.code, 'a'.code), codes)
    }

    @Test
    fun `cancel drops pending keys and callbacks and next gesture works`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, delete)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, delete), at(19, accent))
        send(MotionEvent.ACTION_CANCEL, pointers = arrayOf(at(7, delete), at(19, accent)))
        idle(600)
        assertTrue(codes.isEmpty())
        assertTrue(texts.isEmpty())
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, a)))
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, a)))
        assertEquals(listOf('a'.code), codes)
    }

    @Test
    fun `releasing another finger does not stop held delete repeat`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, delete)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, delete), at(19, b))
        idle(400)
        assertEquals(listOf(Key.CODE_DELETE), codes)
        send(MotionEvent.ACTION_POINTER_UP, 1, at(7, delete), at(19, b))
        idle(50)
        assertEquals(listOf(Key.CODE_DELETE, 'b'.code, Key.CODE_DELETE), codes)
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, delete)))
        val countAfterUp = codes.size
        idle(500)
        assertEquals(countAfterUp, codes.size)
    }

    @Test
    fun `moving another finger does not cancel repeat owner`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, a)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, a), at(19, delete))
        send(MotionEvent.ACTION_MOVE, pointers = arrayOf(at(19, delete), at(7, c)))
        idle(400)
        assertEquals(listOf(Key.CODE_DELETE), codes)
        send(MotionEvent.ACTION_POINTER_UP, 1, at(19, delete), at(7, c))
        idle(50)
        assertEquals(listOf(Key.CODE_DELETE, 'c'.code, Key.CODE_DELETE), codes)
    }

    @Test
    fun `secondary finger can long press after first finger releases`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, a)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, a), at(19, accent))
        send(MotionEvent.ACTION_POINTER_UP, 0, at(7, a), at(19, accent))
        idle(300)
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(19, accent)))
        assertEquals(listOf('a'.code), codes)
        assertEquals(listOf("á"), texts)
    }

    @Test
    fun `unrelated finger cannot commit or dismiss active popup`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, accent)))
        idle(300)
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, accent), at(19, b))
        send(MotionEvent.ACTION_POINTER_UP, 1, at(7, accent), at(19, b))
        assertEquals(listOf('b'.code), codes)
        assertTrue(texts.isEmpty())
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, accent)))
        assertEquals(listOf("á"), texts)
    }

    @Test
    fun `modifier rollover is applied before letter and not toggled twice`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, shift)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, shift), at(19, a))
        send(MotionEvent.ACTION_POINTER_UP, 1, at(7, shift), at(19, a))
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, shift)))
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, b)))
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, b)))
        assertEquals(listOf('a'.code, 'b'.code), codes)
        assertEquals(listOf(true, false), shifts)
    }

    @Test
    fun `changing keyboard cancels old contacts and timers`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, delete)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, delete), at(19, accent))
        view.setKeyboard(keyboard(a, b))
        idle(600)
        send(MotionEvent.ACTION_POINTER_UP, 0, at(7, delete), at(19, accent))
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(19, accent)))
        assertTrue(codes.isEmpty())
        assertTrue(texts.isEmpty())
    }

    @Test
    fun `detaching view cancels pending callbacks`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, delete)))
        root.removeView(view)
        idle(600)
        assertTrue(codes.isEmpty())
    }

    @Test
    fun `layout replacement inside rollover listener cannot emit stale keys`() {
        val mode = key('M', 0, Key.CODE_MODE_CHANGE)
        view.setKeyboard(keyboard(mode, b))
        view.onKeyListener = object : SimpleKeyboardView.OnKeyListener {
            override fun onKey(code: Int, shift: Boolean, ctrl: Boolean, alt: Boolean, fn: Boolean) {
                codes += code
                if (code == Key.CODE_MODE_CHANGE) view.setKeyboard(keyboard(a, b))
            }

            override fun onText(text: CharSequence) {
                texts += text.toString()
            }
        }
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, mode)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, mode), at(19, b))
        send(MotionEvent.ACTION_POINTER_DOWN, 2, at(7, mode), at(19, b), at(23, c))
        send(MotionEvent.ACTION_POINTER_UP, 2, at(7, mode), at(19, b), at(23, c))
        send(MotionEvent.ACTION_POINTER_UP, 0, at(7, mode), at(19, b))
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(19, b)))
        assertEquals(listOf(Key.CODE_MODE_CHANGE), codes)
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, a)))
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, a)))
        assertEquals(listOf(Key.CODE_MODE_CHANGE, 'a'.code), codes)
    }

    @Test
    fun `rollover cancels long press of an already committed contact`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, accent)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, accent), at(19, b))
        send(MotionEvent.ACTION_POINTER_UP, 1, at(7, accent), at(19, b))
        idle(400)
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, accent)))
        assertEquals(listOf('x'.code, 'b'.code), codes)
        assertTrue(texts.isEmpty())
    }

    @Test
    fun `cancelling an open popup does not insert its selected character`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, accent)))
        idle(300)
        send(MotionEvent.ACTION_CANCEL, pointers = arrayOf(at(7, accent)))
        idle(400)
        assertTrue(texts.isEmpty())
        assertTrue(codes.isEmpty())
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, a)))
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, a)))
        assertEquals(listOf('a'.code), codes)
    }

    @Test
    fun `repeat owner release stops its timer while another finger stays down`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, delete)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, delete), at(19, b))
        idle(400)
        send(MotionEvent.ACTION_POINTER_UP, 0, at(7, delete), at(19, b))
        val countAfterRelease = codes.size
        idle(200)
        assertEquals(countAfterRelease, codes.size)
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(19, b)))
        assertEquals(listOf(Key.CODE_DELETE, Key.CODE_DELETE, 'b'.code), codes)
    }

    @Test
    fun `sliding off repeat key cancels its callback and commits destination once`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, delete)))
        send(MotionEvent.ACTION_MOVE, pointers = arrayOf(at(7, c)))
        idle(500)
        assertTrue(codes.isEmpty())
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, c)))
        idle(100)
        assertEquals(listOf('c'.code), codes)
    }

    @Test
    fun `cancelled pointer up drops only that contact without rollover`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, a)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, a), at(19, b))
        send(MotionEvent.ACTION_POINTER_UP, 1, at(7, a), at(19, b), flags = MotionEvent.FLAG_CANCELED)
        assertTrue(codes.isEmpty())
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, a)))
        assertEquals(listOf('a'.code), codes)
    }

    @Test
    fun `cancelling popup owner leaves other finger intact and allows new popup`() {
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, b)))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, at(7, b), at(19, accent))
        idle(300)
        send(MotionEvent.ACTION_POINTER_UP, 1, at(7, b), at(19, accent), flags = MotionEvent.FLAG_CANCELED)
        assertTrue(codes.isEmpty())
        assertTrue(texts.isEmpty())
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, b)))
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(19, accent)))
        idle(300)
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(19, accent)))
        assertEquals(listOf('b'.code), codes)
        assertEquals(listOf("á"), texts)
    }

    @Test
    fun `layout replacement inside repeat callback prevents reposting`() {
        view.onKeyListener = object : SimpleKeyboardView.OnKeyListener {
            override fun onKey(code: Int, shift: Boolean, ctrl: Boolean, alt: Boolean, fn: Boolean) {
                codes += code
                view.setKeyboard(keyboard(a, b))
            }

            override fun onText(text: CharSequence) = Unit
        }
        send(MotionEvent.ACTION_DOWN, pointers = arrayOf(at(7, delete)))
        idle(600)
        send(MotionEvent.ACTION_UP, pointers = arrayOf(at(7, delete)))
        idle(200)
        assertEquals(listOf(Key.CODE_DELETE), codes)
    }

    private data class Pointer(val id: Int, val x: Float, val y: Float)

    private fun at(id: Int, key: Key) = Pointer(id, key.x + key.width / 2f, key.y + key.height / 2f)

    private fun send(action: Int, actionIndex: Int = 0, vararg pointers: Pointer, flags: Int = 0) {
        eventTime = maxOf(eventTime + 5, SystemClock.uptimeMillis())
        val properties = pointers.map { pointer ->
            MotionEvent.PointerProperties().apply {
                id = pointer.id
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }.toTypedArray()
        val coordinates = pointers.map { pointer ->
            MotionEvent.PointerCoords().apply {
                x = pointer.x
                y = pointer.y
                pressure = 1f
                size = 1f
            }
        }.toTypedArray()
        val event = MotionEvent.obtain(
            downTime, eventTime, action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            pointers.size, properties, coordinates, 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_TOUCHSCREEN, flags
        )
        try {
            assertTrue("Touch event must be consumed", view.onTouchEvent(event))
        } finally {
            event.recycle()
        }
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun keyboard(vararg keys: Key) = SimpleKeyboard(
        listOf(KeyboardRow(keys = keys.toMutableList())), 720, 400
    )

    private fun key(char: Char, x: Int, code: Int = char.code, repeatable: Boolean = false) = Key(
        label = char.toString(), code = code, x = x, y = 250, width = 100, height = 100,
        isRepeatable = repeatable
    )
}
