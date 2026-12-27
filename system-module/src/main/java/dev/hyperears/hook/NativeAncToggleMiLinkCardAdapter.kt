package dev.hyperears.hook

import android.content.Context
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.core.view.isVisible
import dev.hyperears.integration.EarbudState
import dev.hyperears.integration.ControlRequest
import dev.hyperears.integration.MiLinkCardPresentationId
import java.lang.ref.WeakReference

/**
 * Whether the host section title must be re-hidden. The host re-shows its
 * 噪声控制 title on its own card updates — including after our render, when
 * the native ANC state broadcast lands — so visibility alone is not a
 * reliable guard: alpha must also stay 0 so a re-shown title never paints
 * over the toggle labels between our re-assertions.
 */
internal fun hostTitleNeedsCorrection(
    replacesTitle: Boolean,
    visibility: Int,
    alpha: Float,
): Boolean = replacesTitle && (visibility != View.INVISIBLE || alpha != 0f)

internal data class MiLinkToggleState(
    val checked: Boolean,
    val enabled: Boolean,
    val available: Boolean = true,
)

/** Model policy supplies state and requests; the shared host owns views and their lifecycle. */
internal interface MiLinkToggleSpec {
    val label: String
    fun render(state: EarbudState): MiLinkToggleState
    fun request(state: EarbudState, checked: Boolean): ControlRequest?
}

internal interface MiLinkToggleDetailsSpec : MiLinkToggleSpec {
    fun openDetails(
        anchor: View,
        address: String,
        environment: MiLinkCardEnvironment,
    ): MiLinkToggleDetails
}

internal interface MiLinkToggleDetails {
    fun render(state: EarbudState)
    fun dismiss()
}

/** Native ANC layout and restoration shared by model-owned, protocol-confirmed toggle options. */
internal open class NativeAncToggleMiLinkCardAdapter(
    final override val presentationId: MiLinkCardPresentationId,
    private val modelLabel: String,
    private val toggles: List<MiLinkToggleSpec>,
) : MiLinkCardAdapter {

    override fun bind(
        root: View,
        address: String,
        environment: MiLinkCardEnvironment,
    ): MiLinkCardBinding? {
        resolveTitleAncCard(root)?.let { host ->
            return bindTitleAccessory(root, host, address, environment)
        }
        resolveEmbeddedAncCard(root)?.let { host ->
            return bindEmbeddedAccessory(root, host, address, environment)
        }
        return null
    }

    private fun bindTitleAccessory(
        root: View,
        host: TitleAncCard,
        address: String,
        environment: MiLinkCardEnvironment,
    ): MiLinkCardBinding? {
        val title = host.title
        val ancCard = host.container
        val parent = title.parent as? ViewGroup ?: return null
        val index = parent.indexOfChild(title).takeIf { it >= 0 } ?: return null
        val originalParams = title.layoutParams
        val originalWidth = originalParams.width
        val originalTitleVisibility = title.visibility

        parent.removeViewAt(index)
        val wrapper = FrameLayout(root.context).apply {
            layoutParams = originalParams.apply {
                width = ViewGroup.LayoutParams.MATCH_PARENT
            }
        }
        title.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        wrapper.addView(title)
        // Multiple options occupy the existing title row rather than overlapping its caption.
        if (toggles.size > 1) title.visibility = View.INVISIBLE

        val accessory = LinearLayout(root.context).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        val controller = createControls(accessory, title, address, environment, fillWidth = toggles.size > 1)
        wrapper.addView(
            accessory,
            FrameLayout.LayoutParams(
                if (toggles.size > 1) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.END or Gravity.CENTER_VERTICAL,
            ),
        )
        parent.addView(wrapper, index)

        return TitleBinding(
            parent = parent,
            originalIndex = index,
            originalLayoutParams = originalParams,
            originalWidth = originalWidth,
            originalTitleVisibility = originalTitleVisibility,
            replacesTitle = toggles.size > 1,
            wrapper = wrapper,
            title = title,
            ancCard = ancCard,
            accessory = accessory,
            controller = controller,
        ).also {
            controller.bind()
            ModuleLog.info(
                "MiLinkUi",
                "bound $modelLabel options=${toggles.map { it.label }} layout=${host.generation.logName}",
            )
        }
    }

    private fun bindEmbeddedAccessory(
        root: View,
        host: EmbeddedAncCard,
        address: String,
        environment: MiLinkCardEnvironment,
    ): MiLinkCardBinding? {
        val parent = host.container.parent as? ViewGroup ?: return null
        val originalIndex = parent.indexOfChild(host.container).takeIf { it >= 0 } ?: return null
        val originalLayoutParams = host.container.layoutParams
        val originalBackground = host.container.background

        val accessory = LinearLayout(root.context).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setPadding(
                root.context.dp(EMBEDDED_HEADER_HORIZONTAL_PADDING_DP),
                0,
                root.context.dp(EMBEDDED_HEADER_HORIZONTAL_PADDING_DP),
                0,
            )
        }
        val controller = createControls(accessory, host.styleSource, address, environment, fillWidth = true)

        val wrapper = LinearLayout(root.context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = originalLayoutParams
            background = originalBackground
        }
        parent.removeViewAt(originalIndex)
        host.container.background = null
        host.container.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        wrapper.addView(
            accessory,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                root.context.dp(EMBEDDED_HEADER_HEIGHT_DP),
            ),
        )
        wrapper.addView(host.container)
        parent.addView(wrapper, originalIndex)

        return EmbeddedBinding(
            parent = parent,
            originalIndex = originalIndex,
            originalLayoutParams = originalLayoutParams,
            originalBackground = originalBackground,
            wrapper = wrapper,
            ancCard = host.container,
            accessory = accessory,
            controller = controller,
        ).also {
            controller.bind()
            ModuleLog.info(
                "MiLinkUi",
                "bound $modelLabel options=${toggles.map { it.label }} layout=embedded-original",
            )
        }
    }

    private class TitleBinding(
        parent: ViewGroup,
        private val originalIndex: Int,
        private val originalLayoutParams: ViewGroup.LayoutParams,
        private val originalWidth: Int,
        private val originalTitleVisibility: Int,
        private val replacesTitle: Boolean,
        wrapper: View,
        title: View,
        ancCard: View,
        accessory: View,
        private val controller: ToggleController,
    ) : MiLinkCardBinding {
        private val parent = WeakReference(parent)
        private val wrapper = WeakReference(wrapper)
        private val title = WeakReference(title)
        private val ancCard = WeakReference(ancCard)
        private val accessory = WeakReference(accessory)
        private val originalTitleAlpha = title.alpha
        private var lastNoiseMode: String? = null
        private var asserting = false

        // The host updates its card on its own schedule (native ANC state
        // broadcast, segmented-control refresh) and re-shows the 噪声控制
        // title then — after our render, so re-hiding in render alone left
        // it overlapping 抗风噪 after a mode switch (v0.5 screenshot). Guard
        // every host-update signal instead of polling: alpha stays 0 so a
        // re-shown title cannot paint, and text/layout/attach changes plus
        // a bounded post-render re-assertion restore INVISIBLE.
        private val delayedAssert = Runnable { assertTitleHidden("render-delayed") }
        private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            assertTitleHidden("layout")
        }
        private val attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = assertTitleHidden("attach")
            override fun onViewDetachedFromWindow(view: View) = Unit
        }
        private val textWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = assertTitleHidden("text")
        }

        init {
            if (replacesTitle) {
                (title as? TextView)?.addTextChangedListener(textWatcher)
                title.addOnLayoutChangeListener(layoutListener)
                title.addOnAttachStateChangeListener(attachListener)
                ancCard.addOnLayoutChangeListener(layoutListener)
                wrapper.addOnLayoutChangeListener(layoutListener)
                assertTitleHidden("bind")
            }
        }

        private fun assertTitleHidden(source: String) {
            if (!replacesTitle || asserting) return
            val title = title.get() ?: return
            if (!hostTitleNeedsCorrection(replacesTitle, title.visibility, title.alpha)) return
            asserting = true
            try {
                title.alpha = 0f
                title.visibility = View.INVISIBLE
            } finally {
                asserting = false
            }
            ModuleLog.info(
                "MiLinkUi",
                "host title re-hidden source=$source noiseMode=$lastNoiseMode",
            )
        }

        override fun render(state: EarbudState) {
            val wrapper = wrapper.get() ?: return
            val title = title.get() ?: return
            val ancCard = ancCard.get() ?: return
            val accessory = accessory.get() ?: return

            lastNoiseMode = state.noiseMode?.name
            wrapper.visibility = ancCard.visibility
            assertTitleHidden("render")
            // Host card refresh for the same state change can land after this
            // render; one bounded delayed re-assertion (deduplicated) covers
            // it without polling. Text/layout guards catch later updates.
            wrapper.removeCallbacks(delayedAssert)
            wrapper.postDelayed(delayedAssert, TITLE_REASSERT_DELAY_MS)
            accessory.visibility =
                if (ancCard.isVisible && (replacesTitle || title.isVisible)) View.VISIBLE else View.GONE
            controller.render(state)
        }

        override fun unbind() {
            val parent = parent.get() ?: return
            val wrapper = wrapper.get() ?: return
            val title = title.get() ?: return
            wrapper.removeCallbacks(delayedAssert)
            if (replacesTitle) {
                (title as? TextView)?.removeTextChangedListener(textWatcher)
                title.removeOnLayoutChangeListener(layoutListener)
                title.removeOnAttachStateChangeListener(attachListener)
                ancCard.get()?.removeOnLayoutChangeListener(layoutListener)
                wrapper.removeOnLayoutChangeListener(layoutListener)
                title.alpha = originalTitleAlpha
            }
            controller.unbind()
            if (wrapper.parent !== parent) return

            (title.parent as? ViewGroup)?.removeView(title)
            parent.removeView(wrapper)
            originalLayoutParams.width = originalWidth
            title.layoutParams = originalLayoutParams
            title.visibility = originalTitleVisibility
            parent.addView(title, originalIndex.coerceAtMost(parent.childCount))
        }
    }

    private class EmbeddedBinding(
        parent: ViewGroup,
        private val originalIndex: Int,
        private val originalLayoutParams: ViewGroup.LayoutParams,
        private val originalBackground: Drawable?,
        wrapper: ViewGroup,
        ancCard: LinearLayout,
        accessory: View,
        private val controller: ToggleController,
    ) : MiLinkCardBinding {
        private val parent = WeakReference(parent)
        private val wrapper = WeakReference(wrapper)
        private val ancCard = WeakReference(ancCard)
        private val accessory = WeakReference(accessory)

        override fun render(state: EarbudState) {
            val wrapper = wrapper.get() ?: return
            val ancCard = ancCard.get() ?: return
            val accessory = accessory.get() ?: return
            wrapper.visibility = ancCard.visibility
            accessory.visibility = if (ancCard.isVisible) View.VISIBLE else View.GONE
            controller.render(state)
        }

        override fun unbind() {
            controller.unbind()
            val parent = parent.get() ?: return
            val wrapper = wrapper.get() ?: return
            val ancCard = ancCard.get() ?: return
            if (wrapper.parent !== parent) return

            (ancCard.parent as? ViewGroup)?.removeView(ancCard)
            parent.removeView(wrapper)
            ancCard.background = originalBackground
            ancCard.layoutParams = originalLayoutParams
            parent.addView(ancCard, originalIndex.coerceAtMost(parent.childCount))
        }
    }

    private fun createControls(
        accessory: LinearLayout,
        style: TextView,
        address: String,
        environment: MiLinkCardEnvironment,
        fillWidth: Boolean,
    ): ToggleController {
        val entries = toggles.mapIndexed { index, spec ->
            val group = LinearLayout(accessory.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                if (index > 0) setPadding(context.dp(LABEL_END_PADDING_DP), 0, 0, 0)
            }
            val label = TextView(accessory.context).apply {
                text = if (spec is MiLinkToggleDetailsSpec) "${spec.label} ›" else spec.label
                setTextColor(style.textColors)
                // Cap at the host title size but never above 15sp: with two
                // toggles sharing the row, an uncapped title size squeezes the
                // first label (e.g. 抗风噪) under its switch.
                val maxLabelPx = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP,
                    MAX_LABEL_TEXT_SP,
                    resources.displayMetrics,
                )
                setTextSize(TypedValue.COMPLEX_UNIT_PX, minOf(style.textSize, maxLabelPx))
                typeface = style.typeface
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                isSingleLine = true
                includeFontPadding = false
                ellipsize = TextUtils.TruncateAt.END
                importantForAccessibility = if (spec is MiLinkToggleDetailsSpec) {
                    View.IMPORTANT_FOR_ACCESSIBILITY_YES
                } else {
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                setPadding(0, 0, context.dp(LABEL_END_PADDING_DP), 0)
            }
            val toggle = createHostToggle(accessory.context, environment.hostClassLoader).apply {
                contentDescription = spec.label
                isSaveEnabled = false
            }
            // In a fill-width group the label takes the weighted space and
            // ellipsizes; the switch always keeps its own slot. (Intrinsic
            // label width + spacer let a long label — e.g. English "Wind
            // noise reduction" — push the left switch out of the group.)
            group.addView(label, LinearLayout.LayoutParams(
                if (fillWidth) 0 else ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (fillWidth) 1f else 0f,
            ))
            group.addView(toggle)
            accessory.addView(group, LinearLayout.LayoutParams(
                if (fillWidth) 0 else ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (fillWidth) 1f else 0f,
            ))
            ToggleEntry(spec, WeakReference(group), WeakReference(label), WeakReference(toggle))
        }
        return ToggleController(entries, address, environment)
    }

    private data class ToggleEntry(
        val spec: MiLinkToggleSpec,
        val group: WeakReference<View>,
        val label: WeakReference<View>,
        val toggle: WeakReference<CompoundButton>,
        var details: MiLinkToggleDetails? = null,
    )

    private class ToggleController(
        private val entries: List<ToggleEntry>,
        private val address: String,
        private val environment: MiLinkCardEnvironment,
    ) {
        private var rendering = false
        private var lastAvailability: List<Boolean>? = null

        fun bind() {
            entries.forEach { entry ->
                entry.toggle.get()?.setOnCheckedChangeListener { button, checked ->
                    onToggleChanged(entry.spec, button, checked)
                }
                (entry.spec as? MiLinkToggleDetailsSpec)?.let { detailsSpec ->
                    entry.label.get()?.setOnClickListener { anchor ->
                        entry.details?.dismiss()
                        entry.details = detailsSpec.openDetails(anchor, address, environment).also {
                            it.render(environment.stateProvider(address))
                        }
                    }
                }
            }
        }

        fun render(state: EarbudState) {
            val availability = entries.map { it.spec.render(state).available }
            if (availability != lastAvailability) {
                lastAvailability = availability
                ModuleLog.info(
                    "MiLinkUi",
                    "card toggles " + entries.zip(availability).joinToString {
                        "${it.first.spec.label}=${if (it.second) "shown" else "hidden"}"
                    } + " adapter=${state.adapter?.id} noiseMode=${state.noiseMode}",
                )
            }
            rendering = true
            try {
                entries.forEach { entry ->
                    entry.details?.render(state)
                    val toggle = entry.toggle.get() ?: return@forEach
                    val value = entry.spec.render(state)
                    // Refresh label text every render (cached and live state
                    // share this path) so a label bound while resources were
                    // unreadable corrects itself instead of staying English.
                    (entry.label.get() as? TextView)?.let { label ->
                        val text = if (entry.spec is MiLinkToggleDetailsSpec) {
                            "${entry.spec.label} ›"
                        } else {
                            entry.spec.label
                        }
                        if (label.text?.toString() != text) label.text = text
                    }
                    toggle.contentDescription = entry.spec.label
                    entry.group.get()?.visibility = if (value.available) View.VISIBLE else View.GONE
                    entry.group.get()?.alpha = if (value.enabled) ENABLED_ALPHA else DISABLED_ALPHA
                    toggle.isChecked = value.checked
                    toggle.isEnabled = value.available && value.enabled
                }
            } finally {
                rendering = false
            }
        }

        fun unbind() {
            entries.forEach { entry ->
                entry.toggle.get()?.setOnCheckedChangeListener(null)
                entry.label.get()?.setOnClickListener(null)
                entry.details?.dismiss()
                entry.details = null
            }
        }

        private fun onToggleChanged(spec: MiLinkToggleSpec, button: CompoundButton, checked: Boolean) {
            if (rendering) return
            val current = environment.stateProvider(address)
            val currentToggleState = spec.render(current)

            // A UI gesture is only a request. Restore the authoritative value until the device
            // reports the new mode through the normal protocol state pipeline.
            rendering = true
            try {
                button.isChecked = currentToggleState.checked
            } finally {
                rendering = false
            }

            if (!currentToggleState.available || !currentToggleState.enabled) return
            val request = spec.request(current, checked) ?: return
            environment.controlSender(
                address,
                request,
            )
        }
    }

    private fun createHostToggle(
        context: Context,
        hostClassLoader: ClassLoader,
    ): CompoundButton = runCatching {
        Class.forName(MIUIX_SLIDING_BUTTON, true, hostClassLoader)
            .asSubclass(CompoundButton::class.java)
            .getConstructor(Context::class.java)
            .newInstance(context)
    }.getOrElse {
        @Suppress("DEPRECATION")
        Switch(context)
    }

    private fun Context.dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun resolveTitleAncCard(root: View): TitleAncCard? =
        resolveSelectAncCard(root) ?: resolveOriginalTitleAncCard(root)

    private fun resolveOriginalTitleAncCard(root: View): TitleAncCard? {
        val originalTitle = root.findMiLinkView(ORIGINAL_ANC_CARD_TITLE_ID) as? TextView
        val originalCard = root.findMiLinkView(ORIGINAL_ANC_CARD_ID)
        if (originalTitle == null || originalCard == null) return null
        return TitleAncCard(
            generation = NativeAncCardGeneration.ORIGINAL,
            title = originalTitle,
            container = originalCard,
        )
    }

    private fun resolveSelectAncCard(root: View): TitleAncCard? {
        val row = NativeAncModeRow.resolve(root, NativeAncModeLayout.SELECT_CARD) ?: return null
        val selectTitle = root.findMiLinkView(row.layout.titleId) as? TextView ?: return null
        return TitleAncCard(
            generation = NativeAncCardGeneration.SELECT_CARD,
            title = selectTitle,
            container = row.container,
        )
    }

    private fun resolveEmbeddedAncCard(root: View): EmbeddedAncCard? {
        val card = root.findMiLinkView(ORIGINAL_ANC_CARD_ID) as? LinearLayout ?: return null
        val transparency = root.findMiLinkView(ORIGINAL_ANC_TRANSPARENCY_ID) ?: return null
        val noiseCancellation =
            root.findMiLinkView(ORIGINAL_ANC_NOISE_CANCELLATION_ID) ?: return null
        val off = root.findMiLinkView(ORIGINAL_ANC_OFF_ID) ?: return null
        val nativeItems = listOf(transparency, noiseCancellation, off)
        if (nativeItems.any { item ->
                item.parent !== card || item.javaClass.name != ORIGINAL_ANC_ITEM_CLASS
            }
        ) {
            return null
        }
        val styleSource = noiseCancellation.findMiLinkView(ORIGINAL_ANC_ITEM_TITLE_ID)
            as? TextView
            ?: return null
        return EmbeddedAncCard(
            container = card,
            styleSource = styleSource,
        )
    }

    private data class TitleAncCard(
        val generation: NativeAncCardGeneration,
        val title: TextView,
        val container: View,
    )

    private data class EmbeddedAncCard(
        val container: LinearLayout,
        val styleSource: TextView,
    )

    private enum class NativeAncCardGeneration(val logName: String) {
        ORIGINAL("original"),
        SELECT_CARD("select-card"),
    }

    private companion object {
        const val ORIGINAL_ANC_CARD_TITLE_ID = "anc_card_title"
        const val ORIGINAL_ANC_CARD_ID = "anc_card"
        const val ORIGINAL_ANC_TRANSPARENCY_ID = "anc_clear"
        const val ORIGINAL_ANC_NOISE_CANCELLATION_ID = "anc_noise_cancel"
        const val ORIGINAL_ANC_OFF_ID = "anc_off"
        const val ORIGINAL_ANC_ITEM_TITLE_ID = "anc_title"
        const val ORIGINAL_ANC_ITEM_CLASS =
            "com.miui.circulate.world.headset.ui.HeadsetControlAncItemView"
        const val MIUIX_SLIDING_BUTTON = "miuix.slidingwidget.widget.SlidingButton"
        const val LABEL_END_PADDING_DP = 8
        const val MAX_LABEL_TEXT_SP = 15f
        const val EMBEDDED_HEADER_HEIGHT_DP = 48
        const val EMBEDDED_HEADER_HORIZONTAL_PADDING_DP = 20
        const val TITLE_REASSERT_DELAY_MS = 200L
        const val ENABLED_ALPHA = 1.0f
        const val DISABLED_ALPHA = 0.45f
    }
}
