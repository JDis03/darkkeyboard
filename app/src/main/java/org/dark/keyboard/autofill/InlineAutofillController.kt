package org.dark.keyboard.autofill

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.LinearLayout
import android.widget.inline.InlineContentView
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import org.dark.keyboard.R
import timber.log.Timber

/**
 * Controller for Android 11+ (API 30+) Inline Autofill Suggestions (e.g., Bitwarden).
 *
 * Responsibilities:
 * - Build InlineSuggestionsRequest with dark theme styling matching DarkKeyboard.
 * - CRITICAL IPC FIX: Use Icon.createWithResource (never Icon.createWithBitmap) so
 *   the style bundle contains NO file descriptors/ashmem, which causes crashes in
 *   client apps (e.g. Vivaldi/Chromium: "Not allowed to write file descriptors here").
 * - Inflate and display InlineContentView items inside the suggestion strip container.
 * - Manage visibility transitions between normal word suggestions and autofill chips.
 * - Ensure non-focusable chips so keyboard input focus is preserved (pattern from Gboard 18).
 * - Safe no-op on Android 5.0 - 10 (API < 30).
 */
class InlineAutofillController(
    private val normalSuggestionBar: View?,
    private val inlineScrollView: View?,
    private val inlineContainer: LinearLayout?
) {

    private var currentSessionId = 0L

    /**
     * Creates an InlineSuggestionsRequest if running on API 30+ (Android 11+).
     * Returns null on older Android versions.
     */
    fun createInlineSuggestionsRequest(context: Context): InlineSuggestionsRequest? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null

        return try {
            createRequestInternal(context)
        } catch (e: Throwable) {
            Timber.w(e, "Failed to create InlineSuggestionsRequest")
            null
        }
    }

    /**
     * Handles the response from the Autofill framework on API 30+.
     * Inflates each InlineSuggestion and adds it to the horizontal container.
     */
    fun handleInlineSuggestionsResponse(response: InlineSuggestionsResponse?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || response == null) return false

        return try {
            handleResponseInternal(response)
        } catch (e: Throwable) {
            Timber.w(e, "Failed to handle InlineSuggestionsResponse")
            false
        }
    }

    /**
     * Clears all autofill chips and restores the normal word suggestion bar.
     */
    fun clear() {
        currentSessionId++
        inlineContainer?.removeAllViews()
        inlineScrollView?.visibility = View.GONE
        normalSuggestionBar?.visibility = View.VISIBLE
    }

    /**
     * Returns whether autofill chips are currently visible on screen.
     */
    fun isShowingInlineSuggestions(): Boolean {
        return inlineScrollView?.visibility == View.VISIBLE && (inlineContainer?.childCount ?: 0) > 0
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun createRequestInternal(context: Context): InlineSuggestionsRequest {
        val density = context.resources.displayMetrics.density
        val minHeightPx = (24 * density).toInt()
        val maxHeightPx = (36 * density).toInt()
        val minWidthPx = (48 * density).toInt()
        val maxWidthPx = (320 * density).toInt()

        val minSize = Size(minWidthPx, minHeightPx)
        val maxSize = Size(maxWidthPx, maxHeightPx)

        val stylesBuilder = UiVersions.newStylesBuilder()

        // CRITICAL: Must use Icon.createWithResource to avoid Ashmem FileDescriptors
        // crossing IPC boundaries into client apps.
        val chipIcon = Icon.createWithResource(context, R.drawable.autofill_inline_chip_bg)

        val v1Style = InlineSuggestionUi.newStyleBuilder()
            .setChipStyle(
                ViewStyle.Builder()
                    .setBackground(chipIcon)
                    .setPadding((8 * density).toInt(), 0, (8 * density).toInt(), 0)
                    .build()
            )
            .setSingleIconChipStyle(
                ViewStyle.Builder()
                    .setBackground(chipIcon)
                    .setPadding((4 * density).toInt(), 0, (4 * density).toInt(), 0)
                    .build()
            )
            .setTitleStyle(
                TextViewStyle.Builder()
                    .setTextColor(Color.parseColor("#ECEFF1"))
                    .setTextSize(13f)
                    .build()
            )
            .setSubtitleStyle(
                TextViewStyle.Builder()
                    .setTextColor(Color.parseColor("#90A4AE"))
                    .setTextSize(11f)
                    .build()
            )
            .build()

        stylesBuilder.addStyle(v1Style)
        val stylesBundle: Bundle = stylesBuilder.build()

        val presentationSpec = InlinePresentationSpec.Builder(minSize, maxSize)
            .setStyle(stylesBundle)
            .build()

        return InlineSuggestionsRequest.Builder(listOf(presentationSpec))
            .setMaxSuggestionCount(6)
            .build()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun handleResponseInternal(response: InlineSuggestionsResponse): Boolean {
        val suggestions = response.inlineSuggestions
        if (suggestions.isEmpty()) {
            clear()
            return false
        }

        val container = inlineContainer ?: return false
        val context = container.context

        container.removeAllViews()
        val thisSession = ++currentSessionId

        val density = context.resources.displayMetrics.density
        val chipMargin = (4 * density).toInt()

        for (suggestion in suggestions) {
            val size = Size(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            suggestion.inflate(context, size, context.mainExecutor) { view: InlineContentView? ->
                if (view != null && thisSession == currentSessionId) {
                    // Pattern reversed from Gboard ProactiveSuggestionsClippableHolderView:
                    // Chip must be non-focusable so it doesn't steal focus from editor
                    view.isFocusable = false

                    val params = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    ).apply {
                        marginStart = chipMargin
                        marginEnd = chipMargin
                    }
                    container.addView(view, params)

                    // Show autofill strip and hide text suggestion bar
                    inlineScrollView?.visibility = View.VISIBLE
                    normalSuggestionBar?.visibility = View.GONE
                }
            }
        }

        return true
    }
}
