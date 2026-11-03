package org.dark.keyboard.autofill

import android.content.Context
import android.os.Build
import android.view.View
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class InlineAutofillControllerTest {

    private lateinit var context: Context
    private lateinit var normalBar: View
    private lateinit var scrollView: HorizontalScrollView
    private lateinit var stripContainer: LinearLayout
    private lateinit var controller: InlineAutofillController

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val root = FrameLayout(context)
        normalBar = View(context)
        scrollView = HorizontalScrollView(context).apply { visibility = View.GONE }
        stripContainer = LinearLayout(context)
        scrollView.addView(stripContainer)
        root.addView(normalBar)
        root.addView(scrollView)

        controller = InlineAutofillController(
            normalSuggestionBar = normalBar,
            inlineScrollView = scrollView,
            inlineContainer = stripContainer
        )
    }

    @Test
    @Config(sdk = [21])
    fun `legacy Android versions fail-safe to null and no-op`() {
        val request = controller.createInlineSuggestionsRequest(context)
        assertNull("Android < 30 must return null for InlineSuggestionsRequest", request)

        val response = mock<InlineSuggestionsResponse>()
        val handled = controller.handleInlineSuggestionsResponse(response)
        assertFalse("Android < 30 must return false and not crash", handled)
        assertEquals(View.VISIBLE, normalBar.visibility)
        assertEquals(View.GONE, scrollView.visibility)
    }

    @Test
    @Config(sdk = [33])
    fun `API 30+ builds valid InlineSuggestionsRequest with dark theme specs`() {
        val request = controller.createInlineSuggestionsRequest(context)
        assertNotNull("Android 30+ must build non-null InlineSuggestionsRequest", request)
        request?.let {
            assertEquals(6, it.maxSuggestionCount)
            assertFalse(it.inlinePresentationSpecs.isEmpty())
            val spec = it.inlinePresentationSpecs.first()
            assertNotNull(spec.style)
            assertTrue(spec.minSize.height > 0)
            assertTrue(spec.maxSize.width >= spec.minSize.width)
        }
    }

    @Test
    @Config(sdk = [33])
    fun `empty response clears views and restores normal suggestion bar`() {
        // Pre-populate with a dummy child to simulate active strip
        stripContainer.addView(View(context))
        scrollView.visibility = View.VISIBLE
        normalBar.visibility = View.GONE
        assertTrue(controller.isShowingInlineSuggestions())

        val emptyResponse = mock<InlineSuggestionsResponse>()
        whenever(emptyResponse.inlineSuggestions).thenReturn(emptyList())

        val result = controller.handleInlineSuggestionsResponse(emptyResponse)
        assertFalse(result)
        assertEquals(0, stripContainer.childCount)
        assertEquals(View.GONE, scrollView.visibility)
        assertEquals(View.VISIBLE, normalBar.visibility)
        assertFalse(controller.isShowingInlineSuggestions())
    }

    @Test
    @Config(sdk = [33])
    fun `response with suggestions inflates chips and makes them non-focusable`() {
        val suggestion = mock<android.view.inputmethod.InlineSuggestion>()
        val dummyContentView = mock<android.widget.inline.InlineContentView>()
        whenever(dummyContentView.layoutParams).thenReturn(LinearLayout.LayoutParams(100, 100))

        // When inflate is called, immediately invoke the callback with dummyContentView
        org.mockito.kotlin.doAnswer { invocation ->
            val callback = invocation.getArgument<java.util.function.Consumer<android.widget.inline.InlineContentView>>(3)
            callback.accept(dummyContentView)
            null
        }.whenever(suggestion).inflate(
            org.mockito.kotlin.any(),
            org.mockito.kotlin.any(),
            org.mockito.kotlin.any(),
            org.mockito.kotlin.any()
        )

        val response = mock<InlineSuggestionsResponse>()
        whenever(response.inlineSuggestions).thenReturn(listOf(suggestion))

        val handled = controller.handleInlineSuggestionsResponse(response)
        assertTrue("Must return true when suggestions are processed", handled)

        // Verify non-focusable pattern from Gboard
        org.mockito.kotlin.verify(dummyContentView).isFocusable = false
        assertEquals(1, stripContainer.childCount)
        assertEquals(View.VISIBLE, scrollView.visibility)
        assertEquals(View.GONE, normalBar.visibility)
        assertTrue(controller.isShowingInlineSuggestions())
    }

    @Test
    @Config(sdk = [33])
    fun `clear resets container and restores normal bar`() {
        stripContainer.addView(View(context))
        scrollView.visibility = View.VISIBLE
        normalBar.visibility = View.GONE
        assertTrue(controller.isShowingInlineSuggestions())

        controller.clear()

        assertEquals(0, stripContainer.childCount)
        assertEquals(View.GONE, scrollView.visibility)
        assertEquals(View.VISIBLE, normalBar.visibility)
        assertFalse(controller.isShowingInlineSuggestions())
    }

    @Test
    @Config(sdk = [33])
    fun `specs bundle has no file descriptors and parcels safely`() {
        val request = controller.createInlineSuggestionsRequest(context)
        assertNotNull(request)
        val style = request!!.inlinePresentationSpecs.first().style
        assertNotNull(style)

        val parcel = android.os.Parcel.obtain()
        try {
            parcel.writeBundle(style)
            parcel.setDataPosition(0)
            assertFalse("Must NOT contain file descriptors (prevents client crash)", parcel.hasFileDescriptors())

            val readBack = parcel.readBundle(javaClass.classLoader)
            assertNotNull(readBack)
        } finally {
            parcel.recycle()
        }
    }

    @Test
    @Config(sdk = [33])
    fun `stale responses from older sessions do not inject views after clear`() {
        var lateCallback: java.util.function.Consumer<android.widget.inline.InlineContentView>? = null
        val suggestion = mock<android.view.inputmethod.InlineSuggestion>()
        val dummyContentView = mock<android.widget.inline.InlineContentView>()
        whenever(dummyContentView.layoutParams).thenReturn(LinearLayout.LayoutParams(100, 100))

        org.mockito.kotlin.doAnswer { invocation ->
            lateCallback = invocation.getArgument(3)
            null
        }.whenever(suggestion).inflate(
            org.mockito.kotlin.any(),
            org.mockito.kotlin.any(),
            org.mockito.kotlin.any(),
            org.mockito.kotlin.any()
        )

        val response = mock<InlineSuggestionsResponse>()
        whenever(response.inlineSuggestions).thenReturn(listOf(suggestion))

        controller.handleInlineSuggestionsResponse(response)
        // User starts typing or changes field before the late async callback arrives:
        controller.clear()

        // Now the late callback arrives:
        lateCallback?.accept(dummyContentView)

        // Must still be cleared!
        assertEquals(0, stripContainer.childCount)
        assertEquals(View.GONE, scrollView.visibility)
        assertEquals(View.VISIBLE, normalBar.visibility)
    }

    @Test
    @Config(sdk = [33])
    fun `controller handles null views gracefully without exceptions`() {
        val emptyController = InlineAutofillController(null, null, null)
        assertFalse(emptyController.isShowingInlineSuggestions())
        emptyController.clear() // Must not throw
    }
}
