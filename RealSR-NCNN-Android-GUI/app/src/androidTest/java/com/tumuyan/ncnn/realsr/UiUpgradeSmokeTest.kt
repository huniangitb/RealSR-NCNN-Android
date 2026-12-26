package com.tumuyan.ncnn.realsr

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PointF
import android.os.ParcelFileDescriptor
import android.os.Bundle
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.tumuyan.ncnn.realsr.ui.AppTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.ArrayList
import java.util.UUID

/** Exercises the running UI and decoder; no Compose-test dependency is required. */
@RunWith(AndroidJUnit4::class)
class UiUpgradeSmokeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var preferences: SharedPreferences
    private lateinit var original: Map<String, *>
    private var activity: MainActivity? = null
    private var previewFile: File? = null
    private var workDirectory: File? = null
    private var virtualDisplayId: Int? = null
    private var screenshotDisplayId: Long? = null
    private val changedKeys = setOf(
        "tileSize", "extraPath", "savePath", "ORIENTATION", "PrePng", "PreFrame", "format", "name", "name2",
    )

    @Before
    fun launchApp() {
        assertTrue("Run smoke tests against the debug application", BuildConfig.DEBUG)
        preferences = context.getSharedPreferences("config", Context.MODE_PRIVATE)
        original = preferences.all.filterKeys { it in changedKeys }
        preferences.edit().putInt("tileSize", 0).putString("extraPath", "")
            .putString("savePath", "").putInt("ORIENTATION", 0)
            .putBoolean("PrePng", false).putBoolean("PreFrame", false)
            .putInt("format", 0).putInt("name", 4).putInt("name2", 1).commit()
        workDirectory = File(context.cacheDir, "ui-upgrade-${UUID.randomUUID()}").also {
            assertTrue("Test workspace must be created", it.mkdir())
        }
        instrumentation.uiAutomation.executeShellCommand(
            "pm grant ${context.packageName} android.permission.WRITE_EXTERNAL_STORAGE",
        ).use { descriptor ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        }
        virtualDisplayId = InstrumentationRegistry.getArguments().getString("displayId")?.toIntOrNull()
        screenshotDisplayId = InstrumentationRegistry.getArguments().getString("screenshotDisplayId")?.toLongOrNull()
        val launchIntent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val displayId = virtualDisplayId
        if (displayId == null) {
            activity = instrumentation.startActivitySync(launchIntent) as MainActivity
        } else {
            val component = "${context.packageName}/${MainActivity::class.java.name}"
            val command = "am start --display $displayId -W -n $component"
            var launchOutput = ""
            instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
                launchOutput = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use {
                    it.readBytes().toString(Charsets.UTF_8)
                }
            }
            val deadline = SystemClock.uptimeMillis() + 15_000
            while (activity == null && SystemClock.uptimeMillis() < deadline) {
                instrumentation.runOnMainSync {
                    activity = ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<MainActivity>()
                        .firstOrNull()
                }
                if (activity == null) SystemClock.sleep(100)
            }
            assertTrue("MainActivity must launch on virtual display $displayId. $launchOutput", activity != null)
        }
        instrumentation.waitForIdleSync()
    }

    @Test
    fun countMessagesUseSingularAndPluralEnglishCopy() {
        val english = Configuration(context.resources.configuration).apply {
            setLocale(Locale.US)
        }
        val localized = context.createConfigurationContext(english).resources
        assertEquals(
            "1 model changed",
            localized.getQuantityString(R.plurals.ui_labels_changed, 1, 1),
        )
        assertEquals(
            "2 models changed",
            localized.getQuantityString(R.plurals.ui_labels_changed, 2, 2),
        )
        assertEquals("Imported 1 item", localized.getQuantityString(R.plurals.label_imported, 1, 1))
        assertEquals("Imported 2 items", localized.getQuantityString(R.plurals.label_imported, 2, 2))
        val englishContext = context.createConfigurationContext(english)
        assertEquals(
            "Tuning: 1 session complete · 4 candidates · 5s",
            ProgressLogHelper.getProgressTextFor(
                englishContext,
                "TUNE_PROGRESS: sessions=1 total=-1 cand=4 elapsed=5s",
            ),
        )
        assertEquals(
            "Tuning: 2/3 sessions (66%) · 4 candidates · 5s",
            ProgressLogHelper.getProgressTextFor(
                englishContext,
                "TUNE_PROGRESS: sessions=2 total=3 cand=4 elapsed=5s",
            ),
        )
    }

    @Test
    fun homeShowsTheApplicationNameAsATitle() {
        awaitNode {
            it.isVisibleToUser && it.text?.toString() == context.getString(R.string.app_name)
        }.recycle()
    }

    @Test
    fun aboutShowsTheModelGuideBeforeTheCollapsedCommandReference() {
        clickText(context.getString(R.string.nav_about))
        awaitNode {
            it.isVisibleToUser && it.text?.toString() == context.getString(R.string.about_add_model_title)
        }.recycle()

        val referenceToggle = context.getString(R.string.about_reference_expand)
        awaitNode {
            it.isVisibleToUser && it.text?.toString() == referenceToggle
        }.recycle()
        val referenceMarker = context.getString(R.string.command_reference).trim().take(20)
        val hiddenReferenceNodes = findNodes {
            it.isVisibleToUser && it.text?.toString()?.contains(referenceMarker) == true
        }
        try {
            assertTrue("Long command reference must start collapsed", hiddenReferenceNodes.isEmpty())
        } finally {
            hiddenReferenceNodes.forEach(AccessibilityNodeInfo::recycle)
        }

        clickText(referenceToggle)
        awaitNode {
            it.isVisibleToUser && it.text?.toString()?.contains(referenceMarker) == true
        }.recycle()
    }

    @Test
    fun emptyHomeShowsPreviewGuidance() {
        val current = requireNotNull(activity)
        instrumentation.runOnMainSync {
            current.imagePath = null
            current.hasInput = false
            current.shareEnabled = false
            current.previewUnavailable = false
            current.showImagePreview = false
        }
        awaitNode {
            it.isVisibleToUser && it.text?.toString() == context.getString(R.string.home_preview_empty)
        }.recycle()
    }

    @Test
    fun selectedScaleIsVisibleOnlyOnceOnHome() {
        val current = requireNotNull(activity)
        awaitAssets(current)
        awaitCondition("Selected command must be available before checking its scale") {
            var available = false
            instrumentation.runOnMainSync {
                available = current.command?.getOrNull(current.selectCommand) != null &&
                    current.displayLabels.getOrNull(current.selectCommand) != null
            }
            available
        }
        var selectedScale = ""
        instrumentation.runOnMainSync {
            val index = current.selectCommand
            selectedScale = parseLabelDims(
                current.displayLabels[index],
                current.command?.getOrNull(index).orEmpty(),
            ).second
        }
        assertTrue("Selected command must expose a visible scale", selectedScale.isNotBlank())
        assertSingleVisibleText(selectedScale)
    }

    @After
    fun restoreApp() {
        activity?.let { current ->
            instrumentation.runOnMainSync { current.cancelFileOperation() }
            awaitFileOperation(current)
            instrumentation.runOnMainSync { current.finish() }
            instrumentation.waitForIdleSync()
        }
        previewFile?.delete()
        workDirectory?.deleteRecursively()
        if (::preferences.isInitialized) {
            val editor = preferences.edit()
            changedKeys.forEach { editor.remove(it) }
            original.forEach { (key, value) ->
                when (value) {
                    is Int -> editor.putInt(key, value)
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                }
            }
            editor.commit()
        }
    }

    @Test
    fun settingsSaveChangesRuntimeWithoutLeavingTheActivity() {
        val current = requireNotNull(activity)
        clickText(context.getString(R.string.setting))
        val tile = awaitNode { it.isEditable && it.isVisibleToUser && it.text?.toString() == "0" }
        try {
            assertTrue(tile.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "64") },
            ))
        } finally {
            tile.recycle()
        }
        dismissKeyboard(current)
        clickText(context.getString(R.string.save))
        awaitCondition("Saved tile must reach the running Activity before another onResume") {
            var applied = false
            instrumentation.runOnMainSync { applied = current.tileSize == 64 }
            applied
        }
        assertEquals(64, preferences.getInt("tileSize", -1))
        assertFalse(current.isFinishing)

        val editedTile = awaitNode { it.isEditable && it.isVisibleToUser && it.text?.toString() == "64" }
        try {
            assertTrue(editedTile.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "-1") },
            ))
        } finally {
            editedTile.recycle()
        }
        dismissKeyboard(current)
        clickText(context.getString(R.string.save))
        awaitNode { it.isVisibleToUser && it.text?.toString() == context.getString(R.string.ui_tile_size_error) }.recycle()
        assertEquals("Invalid input must keep the last saved value", 64, preferences.getInt("tileSize", -1))
        instrumentation.runOnMainSync { assertEquals(64, current.tileSize) }
    }

    @Test
    fun samePathNewImageRefreshesWhileLogChangesKeepZoom() {
        val current = requireNotNull(activity)
        val image = File(context.cacheDir, "ui-upgrade-preview.png").also { previewFile = it }
        writeImage(image, 256, 128)
        instrumentation.runOnMainSync { current.showImage(image, "") }
        val first = awaitPreview(current, 256)
        instrumentation.runOnMainSync {
            first.setScaleAndCenter(first.scale * 1.5f, first.center)
        }
        instrumentation.waitForIdleSync()
        var previousScale = 0f
        instrumentation.runOnMainSync {
            previousScale = first.scale
            current.log = "smoke test: progress changed"
        }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            assertEquals("Progress must retain the same decoder View", first, previewViews(current).single())
            assertEquals("Progress must preserve zoom", previousScale, first.scale, 0.001f)
        }

        writeImage(image, 128, 256)
        instrumentation.runOnMainSync { current.showImage(image, "") }
        val refreshed = awaitPreview(current, 128)
        assertTrue("Changed contents at the same path must get a fresh decoder", refreshed !== first)
    }

    @Test
    fun processingOverlayKeepsTheInputVisibleAndClearsOnCompletion() {
        val current = requireNotNull(activity)
        awaitAssets(current)
        val image = File(context.cacheDir, "ui-upgrade-processing.png").also { previewFile = it }
        writeImage(image, 256, 128)
        instrumentation.runOnMainSync {
            current.hasInput = true
            current.fileOperationText = ""
            current.showImage(image, "")
        }

        swipeUp(current)
        val preview = awaitPreview(current, 256)
        val baselineBlue = Color.blue(previewSamplePixel(preview, 0.25f, 0.5f))
        val baselineOutside = previewSamplePixel(preview, 0.5f, 0.05f)
        instrumentation.runOnMainSync {
            current.busy = true
            current.progressText = "Processing: 42%"
        }
        SystemClock.sleep(300)
        val brightnessSamples = buildList {
            repeat(6) {
                add(Color.blue(previewSamplePixel(preview, 0.25f, 0.5f)))
                SystemClock.sleep(150)
            }
        }
        assertTrue(
            "The processing scrim must visibly dim the image (baseline=$baselineBlue samples=$brightnessSamples)",
            brightnessSamples.max() < baselineBlue * 0.80f,
        )
        assertTrue(
            "Image brightness must remain within the intended dimming range",
            brightnessSamples.min() > baselineBlue * 0.55f,
        )
        assertTrue(
            "Image brightness must vary gently while processing",
            brightnessSamples.max() - brightnessSamples.min() >= 4,
        )
        val outsideDuringProcessing = previewSamplePixel(preview, 0.5f, 0.05f)
        assertEquals(
            "Processing scrim must not dim the preview container outside the image",
            baselineOutside,
            outsideDuringProcessing,
        )
        instrumentation.runOnMainSync {
            assertTrue("The source image must stay ready and visible under the processing overlay", preview.isReady)
            assertTrue("The source preview View must remain attached while processing", preview.isAttachedToWindow)
            assertTrue(previewViews(current).contains(preview))
        }

        instrumentation.runOnMainSync {
            current.busy = false
            current.fileOperationText = ""
            current.progressText = ""
        }
        SystemClock.sleep(400)
        assertTrue(
            "The processing scrim must clear after the task finishes",
            Color.blue(previewSamplePixel(preview)) >= baselineBlue * 0.95f,
        )
    }

    private fun previewSamplePixel(
        preview: SubsamplingScaleImageView,
        xFraction: Float = 0.25f,
        yFraction: Float = 0.5f,
    ): Int {
        val samplePosition = IntArray(2)
        var sampleX = 0
        var sampleY = 0
        instrumentation.runOnMainSync {
            preview.getLocationOnScreen(samplePosition)
            sampleX = samplePosition[0] + (preview.width * xFraction).toInt()
            sampleY = samplePosition[1] + (preview.height * yFraction).toInt()
        }
        val screenshot = takeScreenshot()
        return try {
            screenshot.getPixel(sampleX, sampleY)
        } finally {
            screenshot.recycle()
        }
    }

    private fun takeScreenshot(): Bitmap {
        val displayId = screenshotDisplayId ?: return requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        val descriptor = instrumentation.uiAutomation.executeShellCommand("screencap -p -d $displayId")
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
            requireNotNull(BitmapFactory.decodeStream(stream)) { "Could not capture virtual display id $displayId" }
        }
    }

    private fun assertSingleVisibleText(text: String) {
        val nodes = findNodes { it.isVisibleToUser && it.text?.toString() == text }
        try {
            assertEquals("Repeated visible content: $text", 1, nodes.size)
        } finally {
            nodes.forEach(AccessibilityNodeInfo::recycle)
        }
    }

    @Test
    fun successfulImportPublishesPreviewAndFailedImportKeepsIt() {
        val current = requireNotNull(activity)
        awaitAssets(current)
        val source = File(requireNotNull(workDirectory), "input-filename-must-stay-hidden.png")
        writeImage(source, 192, 96)
        val sourceHash = fileHash(source)
        var priorRevision = 0L
        instrumentation.runOnMainSync {
            priorRevision = current.imageRevision
            current.handleSelectedImages(arrayListOf(Uri.fromFile(source)))
            assertTrue("Import must expose an active stage immediately", current.fileOperationActive)
        }
        awaitFileOperation(current)
        val installed = requireNotNull(current.inputFile)
        assertArrayEquals("PNG input must retain source bytes", sourceHash, fileHash(installed))
        assertDimensions(installed, 192, 96)
        instrumentation.runOnMainSync {
            assertTrue(current.hasInput)
            assertTrue(current.showImagePreview)
            assertEquals(installed.absolutePath, current.imagePath)
            assertTrue("A completed import must publish a new image revision", current.imageRevision > priorRevision)
        }
        val inputSummaryNodes = findNodes {
            it.isVisibleToUser && it.text?.toString() == context.getString(R.string.home_input_selected)
        }
        try {
            assertTrue("The redundant input summary above the preview must stay removed", inputSummaryNodes.isEmpty())
        } finally {
            inputSummaryNodes.forEach(AccessibilityNodeInfo::recycle)
        }
        val filenameNodes = findNodes {
            it.isVisibleToUser && listOf(it.text, it.contentDescription).any { label ->
                label?.toString()?.let { text ->
                    text.contains(source.nameWithoutExtension) || text.contains(installed.name)
                } == true
            }
        }
        try {
            assertTrue("Input filenames must stay hidden while the image preview remains visible", filenameNodes.isEmpty())
        } finally {
            filenameNodes.forEach(AccessibilityNodeInfo::recycle)
        }
        awaitPreview(current, 192)

        val installedHash = fileHash(installed)
        val missing = File(requireNotNull(workDirectory), "does-not-exist.png")
        instrumentation.runOnMainSync {
            priorRevision = current.imageRevision
            current.handleSelectedImages(arrayListOf(Uri.fromFile(missing)))
        }
        awaitFileOperation(current)
        assertArrayEquals("Unreadable URI must not replace the previous input", installedHash, fileHash(installed))
        instrumentation.runOnMainSync {
            assertTrue(current.hasInput)
            assertEquals(installed.absolutePath, current.imagePath)
            assertEquals("Failed import must retain the visible input", priorRevision, current.imageRevision)
        }
        assertNoImportResidue(current)
    }

    @Test
    fun completionAndActualResolutionAppearBelowThePreview() {
        val current = requireNotNull(activity)
        awaitAssets(current)
        val input = File(requireNotNull(workDirectory), "dimensions-input.png")
        val output = File(requireNotNull(workDirectory), "dimensions-output.png")
        writeImage(input, 192, 96)
        writeImage(output, 384, 192)
        instrumentation.runOnMainSync {
            current.hasInput = true
            current.shareEnabled = false
            current.busy = false
            current.taskFeedback = ""
            current.progressText = ""
            current.showImage(input, "")
        }
        awaitPreview(current, 192)
        val inputDimensions = context.getString(R.string.preview_dimensions, 192, 96)
        assertDetailsBelowPreview(current, inputDimensions)
        assertSingleVisibleText(inputDimensions)

        val completion = "Smoke result completed with actual dimensions"
        instrumentation.runOnMainSync {
            current.showImage(output, "")
            current.taskFeedback = completion
            current.shareEnabled = true
            current.progressText = context.getString(R.string.done)
            current.busy = false
        }
        awaitPreview(current, 384)
        val outputDimensions = context.getString(R.string.preview_dimensions, 384, 192)
        assertDetailsBelowPreview(current, outputDimensions)
        assertSingleVisibleText(outputDimensions)
        assertDetailsBelowPreview(current, completion)
        assertSingleVisibleText(completion)
        val duplicateDoneNodes = findNodes {
            it.isVisibleToUser && it.text?.toString() == context.getString(R.string.done)
        }
        try {
            assertTrue("Completed progress must not remain in the top app bar", duplicateDoneNodes.isEmpty())
        } finally {
            duplicateDoneNodes.forEach(AccessibilityNodeInfo::recycle)
        }
    }

    private fun showHomeWithLog(widthDp: Int, heightDp: Int, mode: Int): String {
        val current = requireNotNull(activity)
        awaitAssets(current)
        val sample = "[test] diagnostic output"
        instrumentation.runOnMainSync {
            current.log = sample
            val decor = current.window.decorView
            val density = minOf(decor.width.toFloat() / widthDp, decor.height.toFloat() / heightDp)
            current.setContent {
                CompositionLocalProvider(LocalDensity provides Density(density)) {
                    Box(Modifier.widthIn(max = widthDp.dp).heightIn(max = heightDp.dp)) {
                        AppTheme(colorMode = mode) { current.MainScreen() }
                    }
                }
            }
        }
        instrumentation.waitForIdleSync()
        return sample
    }

    @Test
    fun wideHomeKeepsDiagnosticLogBelowActions() {
        val sample = showHomeWithLog(1100, 740, 2)
        fun bounds(text: String): android.graphics.Rect {
            val node = awaitNode { it.isVisibleToUser && it.text?.toString() == text }
            return try { android.graphics.Rect().also(node::getBoundsInScreen) } finally { node.recycle() }
        }
        val logBounds = bounds(sample)
        val runBounds = bounds(context.getString(R.string.run))
        val previewBounds = bounds(context.getString(R.string.home_preview_title))
        assertTrue(logBounds.top > runBounds.bottom && logBounds.right < previewBounds.left)
        assertSingleVisibleText(context.getString(R.string.home_log_title))
        val toggles = setOf(context.getString(R.string.home_show_log), context.getString(R.string.home_hide_log))
        assertTrue(findNode { it.text?.toString() in toggles } == null)

        val current = requireNotNull(activity)
        instrumentation.runOnMainSync { current.log = (1..100).joinToString("\n") { "$sample $it" } }
        var scrollNode: AccessibilityNodeInfo? = null
        awaitCondition("A long log should have its own scrollable area below Run") {
            if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
            scrollNode = findNode { node ->
                val area = android.graphics.Rect().also(node::getBoundsInScreen)
                node.isVisibleToUser && area.top >= runBounds.bottom && area.right < previewBounds.left &&
                    node.actionList.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id }
            }
            scrollNode != null
        }
        val scroll = requireNotNull(scrollNode)
        try {
            assertTrue(scroll.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id))
            awaitCondition("Long logs must scroll independently of the action buttons") {
                scroll.refresh() && scroll.actionList.any {
                    it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
                }
            }
            assertEquals(runBounds, bounds(context.getString(R.string.run)))
        } finally {
            scroll.recycle()
        }
    }

    @Test
    fun phoneHomeCanExpandAndCollapseDiagnosticLog() {
        val sample = showHomeWithLog(420, 1100, 1)
        val show = context.getString(R.string.home_show_log)
        val hide = context.getString(R.string.home_hide_log)
        fun awaitLog(expanded: Boolean) {
            val label = if (expanded) hide else show
            awaitCondition("Expected log toggle $label and expanded=$expanded") {
                // The same accessibility node is reused when only the button label changes.
                if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
                val toggle = findNode { it.isVisibleToUser && it.text?.toString() == label }
                val content = findNode { it.isVisibleToUser && it.text?.toString() == sample }
                toggle?.recycle()
                content?.recycle()
                toggle != null && (content != null) == expanded
            }
        }
        awaitLog(false)
        clickText(show)
        awaitLog(true)
        clickText(hide)
        awaitLog(false)
    }

    @Test
    fun comparisonUsesTheDrawnCropFromTheFirstFrameThroughZoomOut() {
        val output = File(requireNotNull(workDirectory), "output.png")
        writeImage(output, 256, 128)
        val preview = Bitmap.createBitmap(128, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val input = Bitmap.createBitmap(128, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val frame = Bitmap.createBitmap(120, 240, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync {
            val view = ComparisonPreviewView(requireNotNull(activity))
            try {
                view.setImagePath(output.absolutePath, 1L, preview, 256, 128)
                view.comparisonBitmap = input
                view.layout(0, 0, frame.width, frame.height)
                val canvas = Canvas(frame)
                // Draw before the async decoder can deliver any callbacks to the main thread.
                view.draw(canvas)
                assertEquals("Original must fill the first cropped frame", Color.RED, frame.getPixel(10, 10))
                assertEquals(Color.BLUE, frame.getPixel(110, 10))
                view.setScaleAndCenter(view.minScale, PointF(128f, 64f))
                frame.eraseColor(Color.BLACK)
                view.draw(canvas)
                assertEquals("Both halves must leave the fitted margins clear", Color.BLACK, frame.getPixel(10, 10))
                assertEquals(Color.BLACK, frame.getPixel(110, 10))
                assertEquals(Color.RED, frame.getPixel(10, 120))
                assertEquals(Color.BLUE, frame.getPixel(110, 120))
            } finally {
                view.recycle()
                input.recycle()
                preview.recycle()
                frame.recycle()
            }
        }
    }

    @Test
    fun fullscreenComparisonIsReadyOnFirstOpenAndCanBeReopened() {
        val current = requireNotNull(activity)
        awaitAssets(current)
        val root = requireNotNull(workDirectory)
        val input = File(root, "input.png")
        val output = File(root, "output.png")
        // Small source dimensions exceed the view's DPI-based maximum at fullscreen crop scale.
        writeImage(input, 128, 64)
        writeImage(output, 256, 128)
        instrumentation.runOnMainSync {
            current.dir = root.absolutePath
            current.hasInput = true
            current.shareEnabled = true
            current.busy = false
            current.taskFeedback = ""
            current.showImage(output, "")
        }
        awaitPreview(current, 256)

        val openedAt = SystemClock.uptimeMillis()
        clickText(context.getString(R.string.preview_fullscreen))
        awaitNode {
            it.isVisibleToUser && it.text?.toString() == context.getString(R.string.preview_before)
        }.recycle()
        awaitNode {
            it.isVisibleToUser && it.text?.toString() == context.getString(R.string.preview_after)
        }.recycle()
        assertTrue(
            "The warmed before/after comparison should be available promptly on first entry",
            SystemClock.uptimeMillis() - openedAt < 1_000,
        )
        var comparisonView: ComparisonPreviewView? = null
        awaitCondition("Fullscreen image viewport must fill the available display area") {
            instrumentation.runOnMainSync {
                comparisonView = previewViews(current).filterIsInstance<ComparisonPreviewView>().singleOrNull()
            }
            comparisonView?.let { viewport ->
                val decor = current.window.decorView
                viewport.width >= decor.width * 0.95f &&
                    viewport.height >= decor.height * 0.95f &&
                    !viewport.clipToOutline
            } == true
        }
        awaitCondition("Fullscreen output image must be ready before checking its edge pixels") {
            var ready = false
            instrumentation.runOnMainSync {
                ready = comparisonView?.isReady == true
            }
            ready
        }
        SystemClock.sleep(240)
        val screenshot = takeScreenshot()
        try {
            val origin = IntArray(2)
            instrumentation.runOnMainSync { comparisonView?.getLocationOnScreen(origin) }
            val edgePoints = listOf(
                // Sample each edge away from the close button and the comparison labels.
                0.30f to 0.08f,
                0.70f to 0.08f,
                0.30f to 0.92f,
                0.70f to 0.92f,
                0.08f to 0.50f,
                0.92f to 0.50f,
            )
            edgePoints.forEach { (xFraction, yFraction) ->
                val x = origin[0] + (comparisonView!!.width * xFraction).toInt()
                val y = origin[1] + (comparisonView!!.height * yFraction).toInt()
                val pixel = screenshot.getPixel(x, y)
                assertTrue(
                    "Fullscreen image should reach the display edges without broad black margins " +
                        "(x=$xFraction, y=$yFraction, pixel=#${Integer.toHexString(pixel)})",
                    Color.red(pixel) < 24 && Color.green(pixel) < 24 && Color.blue(pixel) > 220,
                )
            }
        } finally {
            screenshot.recycle()
        }
        var fitScale = 0f
        instrumentation.runOnMainSync {
            val imageView = requireNotNull(comparisonView)
            val initialScale = imageView.scale
            fitScale = imageView.minScale
            val cropScale = maxOf(
                imageView.width.toFloat() / imageView.sWidth,
                imageView.height.toFloat() / imageView.sHeight,
            )
            assertTrue(
                "The maximum zoom must allow a low-resolution source to fill the fullscreen viewport",
                imageView.maxScale >= cropScale * 0.99f,
            )
            assertTrue(
                "The initial zoom must reach the scale needed to crop-fill the fullscreen viewport",
                initialScale >= cropScale * 0.99f,
            )
            assertTrue(
                "Fullscreen should start cropped to fill the screen, while allowing zoom out to the full image",
                initialScale > fitScale * 1.01f,
            )
            assertTrue(
                "The minimum zoom must fit the complete source inside the fullscreen viewport",
                imageView.sWidth * fitScale <= imageView.width * 1.01f &&
                    imageView.sHeight * fitScale <= imageView.height * 1.01f,
            )
            imageView.setScaleAndCenter(
                fitScale,
                imageView.center ?: PointF(imageView.sWidth / 2f, imageView.sHeight / 2f),
            )
        }
        awaitCondition("The fullscreen image must zoom out from the initial crop") {
            var zoomedOut = false
            instrumentation.runOnMainSync {
                val imageView = comparisonView
                zoomedOut = imageView != null && imageView.scale <= fitScale * 1.02f
            }
            zoomedOut
        }
        clickText(context.getString(R.string.preview_close))
        clickText(context.getString(R.string.preview_fullscreen))
        awaitNode {
            it.isVisibleToUser && it.text?.toString() == context.getString(R.string.preview_before)
        }.recycle()
        awaitNode {
            it.isVisibleToUser && it.text?.toString() == context.getString(R.string.preview_after)
        }.recycle()
        clickText(context.getString(R.string.preview_close))
    }

    @Test
    fun cancellingStagedBatchKeepsThePreviousInputAndRemovesTemporaryFiles() {
        val current = requireNotNull(activity)
        awaitAssets(current)
        val source = File(requireNotNull(workDirectory), "batch.png")
        writeImage(source, 1024, 512)
        instrumentation.runOnMainSync { current.handleSelectedImages(arrayListOf(Uri.fromFile(source))) }
        awaitFileOperation(current)
        val input = requireNotNull(current.inputFile)
        val installedHash = fileHash(input)
        val batch = ArrayList<Uri>().apply { repeat(2048) { add(Uri.fromFile(source)) } }
        instrumentation.runOnMainSync { current.handleSelectedImages(batch) }
        // Cancel only after a real IO worker creates its staging directory.
        val stageDeadline = SystemClock.uptimeMillis() + 5_000
        var stageObserved = false
        while (!stageObserved && SystemClock.uptimeMillis() < stageDeadline) {
            stageObserved = File(current.dir).listFiles()?.any { it.name.startsWith(".import-") && it.isDirectory } == true
            if (!stageObserved) SystemClock.sleep(5)
        }
        assertTrue("Batch worker must start staging before cancellation", stageObserved)
        instrumentation.runOnMainSync {
            assertTrue("Large batch must still be active", current.fileOperationActive)
            current.cancelFileOperation()
        }
        awaitFileOperation(current)
        assertArrayEquals("Cancelled import must retain the previous input", installedHash, fileHash(input))
        assertDimensions(input, 1024, 512)
        instrumentation.runOnMainSync {
            assertTrue(current.hasInput)
            assertEquals(input.absolutePath, current.imagePath)
        }
        assertNoImportResidue(current)
    }

    @Test
    fun repeatedPngSavesUseDistinctPathsAndKeepTheFirstResult() {
        val current = requireNotNull(activity)
        awaitAssets(current)
        val exports = File(requireNotNull(workDirectory), "exports").also { assertTrue(it.mkdir()) }
        val output = requireNotNull(current.outputFile)
        writeImage(output, 160, 80)
        val firstSourceHash = fileHash(output)
        instrumentation.runOnMainSync {
            current.format = 0
            current.name = 4
            current.inputFileName = "same-name"
            current.savePath = exports.absolutePath
            current.inputIsGifAnimation = false
            current.shareEnabled = true
            current.outputSavePath = ""
            current.saveOutput()
            assertTrue("Save must expose the worker stage", current.fileOperationActive)
        }
        awaitFileOperation(current)
        var firstPath = ""
        instrumentation.runOnMainSync { firstPath = current.outputSavePath }
        val first = File(firstPath)
        assertEquals(exports.canonicalFile, first.parentFile?.canonicalFile)
        assertTrue("First save must create a file", first.isFile)
        assertArrayEquals(firstSourceHash, fileHash(first))

        writeImage(output, 80, 160)
        val secondSourceHash = fileHash(output)
        instrumentation.runOnMainSync { current.saveOutput() }
        awaitFileOperation(current)
        var secondPath = ""
        instrumentation.runOnMainSync { secondPath = current.outputSavePath }
        val second = File(secondPath)
        assertTrue("Repeated save must choose another output path", second.canonicalPath != first.canonicalPath)
        assertArrayEquals("The first export must never be overwritten", firstSourceHash, fileHash(first))
        assertArrayEquals("The new export must contain the current output", secondSourceHash, fileHash(second))
        assertDimensions(second, 80, 160)
        assertEquals("Exactly two completed exports expected", 2, exports.listFiles()?.size)
        assertFalse("No partial save file may remain", exports.listFiles()?.any { it.name.startsWith(".save-") } == true)
    }

    private fun awaitAssets(current: MainActivity) {
        awaitCondition("Bundled assets must be ready") {
            var ready = false
            instrumentation.runOnMainSync { ready = current.assetsReady }
            ready
        }
    }

    private fun awaitFileOperation(current: MainActivity) {
        awaitCondition("File worker must finish its cleanup") {
            var finished = false
            instrumentation.runOnMainSync {
                finished = !current.fileOperationActive && current.fileOperationJob == null
            }
            finished
        }
        instrumentation.waitForIdleSync()
    }

    private fun assertNoImportResidue(current: MainActivity) {
        val residue = File(current.dir).listFiles().orEmpty().filter {
            it.name.startsWith(".import-") || it.name.startsWith(".previous-")
        }
        assertTrue("Import temporary files remain: ${residue.map { it.name }}", residue.isEmpty())
    }

    private fun fileHash(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest()
    }

    private fun assertDimensions(file: File, width: Int, height: Int) {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        assertEquals("Decoded width", width, options.outWidth)
        assertEquals("Decoded height", height, options.outHeight)
    }

    private fun writeImage(file: File, width: Int, height: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.BLUE)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun awaitPreview(current: Activity, expectedWidth: Int): SubsamplingScaleImageView {
        var result: SubsamplingScaleImageView? = null
        awaitCondition("Preview must decode width $expectedWidth") {
            var previewIsComposed = false
            instrumentation.runOnMainSync {
                val views = previewViews(current)
                previewIsComposed = views.isNotEmpty()
                result = views.firstOrNull { it.isReady && it.sWidth == expectedWidth }
            }
            if (!previewIsComposed) {
                findNode { node ->
                    node.isVisibleToUser && node.actionList.any {
                        it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
                    }
                }?.let { scroll ->
                    try { scroll.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id) }
                    finally { scroll.recycle() }
                }
                swipeUp(current)
                SystemClock.sleep(100)
            }
            result != null
        }
        return requireNotNull(result)
    }

    private fun previewViews(current: Activity): List<SubsamplingScaleImageView> = buildList {
        fun collect(view: View) {
            if (view is SubsamplingScaleImageView) add(view)
            if (view is ViewGroup) for (index in 0 until view.childCount) collect(view.getChildAt(index))
        }
        collect(current.window.decorView)
    }

    private fun assertDetailsBelowPreview(current: Activity, text: String) {
        var detail: AccessibilityNodeInfo? = null
        awaitCondition("Expected visible image details: $text") {
            detail = findNode { it.isVisibleToUser && it.text?.toString() == text }
            if (detail == null) {
                val previewCenter = IntArray(2)
                instrumentation.runOnMainSync {
                    previewViews(current).firstOrNull()?.let { preview ->
                        preview.getLocationOnScreen(previewCenter)
                        previewCenter[0] += preview.width / 2
                    }
                }
                findNode { node ->
                    val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                    node.isVisibleToUser && previewCenter[0] in bounds.left until bounds.right &&
                        node.actionList.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id }
                }?.let { scroll ->
                    try { scroll.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id) }
                    finally { scroll.recycle() }
                }
                instrumentation.waitForIdleSync()
            }
            detail != null
        }
        val node = requireNotNull(detail)
        try {
            val detailBounds = android.graphics.Rect().also(node::getBoundsInScreen)
            instrumentation.runOnMainSync {
                val preview = previewViews(current).single()
                val position = IntArray(2).also(preview::getLocationOnScreen)
                assertTrue("Image details must be below the image: $text",
                    detailBounds.top >= position[1] + preview.height)
            }
        } finally {
            node.recycle()
        }
    }

    private fun clickText(text: String) {
        val matchesText: (AccessibilityNodeInfo) -> Boolean = {
            it.isVisibleToUser && (it.text?.toString() == text || it.contentDescription?.toString() == text)
        }
        var candidates = findNodes(matchesText)
        if (candidates.isEmpty()) {
            awaitCondition("Expected accessible UI element: $text") {
                candidates = findNodes(matchesText)
                candidates.isNotEmpty()
            }
        }

        val clickChains = mutableListOf<String>()
        var clicked = false
        try {
            for (candidate in candidates) {
                val clickChain = mutableListOf<String>()
                var hasClickableTarget = false
                var node: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(candidate)
                try {
                    while (node != null) {
                        val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                        clickChain += "${node.className} text=${node.text} desc=${node.contentDescription} enabled=${node.isEnabled} clickable=${node.isClickable} actions=${node.actionList.map { it.id }} bounds=$bounds"
                        val supportsClick = node.isClickable || node.actionList.any {
                            it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK.id
                        }
                        if (node.isEnabled && supportsClick) {
                            hasClickableTarget = true
                            if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                                clicked = true
                                break
                            }
                        }
                        val parent = node.parent
                        node.recycle()
                        node = parent
                    }
                } finally {
                    node?.recycle()
                }
                if (!clicked && hasClickableTarget) {
                    val bounds = android.graphics.Rect().also(candidate::getBoundsInScreen)
                    if (!bounds.isEmpty && tap(bounds.centerX().toFloat(), bounds.centerY().toFloat())) {
                        clicked = true
                        clickChain += "injected tap at ${bounds.centerX()},${bounds.centerY()}"
                    }
                }
                clickChains += clickChain.joinToString(" -> ")
                if (clicked) break
            }
            assertTrue("No enabled clickable accessibility node for $text; $clickChains", clicked)
        } finally {
            candidates.forEach(AccessibilityNodeInfo::recycle)
        }
        instrumentation.waitForIdleSync()
    }

    private fun tap(x: Float, y: Float): Boolean {
        virtualDisplayId?.let { displayId ->
            runInputCommand("input -d $displayId tap ${x.toInt()} ${y.toInt()}")
            return true
        }
        val downTime = SystemClock.uptimeMillis()
        val down = android.view.MotionEvent.obtain(
            downTime, downTime, android.view.MotionEvent.ACTION_DOWN, x, y, 0,
        )
        val up = android.view.MotionEvent.obtain(
            downTime, downTime + 50, android.view.MotionEvent.ACTION_UP, x, y, 0,
        )
        return try {
            val downInjected = instrumentation.uiAutomation.injectInputEvent(down, true)
            SystemClock.sleep(50)
            val upInjected = instrumentation.uiAutomation.injectInputEvent(up, true)
            downInjected && upInjected
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    private fun swipeUp(current: Activity) {
        var width = 0
        var height = 0
        instrumentation.runOnMainSync {
            width = current.window.decorView.width
            height = current.window.decorView.height
        }
        if (width <= 0 || height <= 0) return
        val x = width / 2f
        val startY = height * 0.82f
        val endY = height * 0.24f
        virtualDisplayId?.let { displayId ->
            runInputCommand(
                "input -d $displayId swipe ${x.toInt()} ${startY.toInt()} ${x.toInt()} ${endY.toInt()} 180",
            )
            return
        }
        val downTime = SystemClock.uptimeMillis()
        val down = android.view.MotionEvent.obtain(
            downTime, downTime, android.view.MotionEvent.ACTION_DOWN, x, startY, 0,
        )
        try {
            instrumentation.uiAutomation.injectInputEvent(down, true)
            repeat(6) { index ->
                val fraction = (index + 1) / 6f
                val event = android.view.MotionEvent.obtain(
                    downTime,
                    SystemClock.uptimeMillis(),
                    android.view.MotionEvent.ACTION_MOVE,
                    x,
                    startY + (endY - startY) * fraction,
                    0,
                )
                try { instrumentation.uiAutomation.injectInputEvent(event, true) }
                finally { event.recycle() }
                SystemClock.sleep(24)
            }
            val up = android.view.MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), android.view.MotionEvent.ACTION_UP, x, endY, 0,
            )
            try { instrumentation.uiAutomation.injectInputEvent(up, true) }
            finally { up.recycle() }
        } finally {
            down.recycle()
        }
    }

    private fun runInputCommand(command: String) {
        instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        }
    }

    private fun dismissKeyboard(current: Activity) {
        instrumentation.runOnMainSync {
            val inputMethodManager = current.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            inputMethodManager?.hideSoftInputFromWindow(current.window.decorView.windowToken, 0)
            current.currentFocus?.clearFocus()
        }
        instrumentation.waitForIdleSync()
    }

    private fun awaitNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        var result: AccessibilityNodeInfo? = null
        awaitCondition("Expected accessible UI element") {
            result = findNode(predicate)
            result != null
        }
        return requireNotNull(result)
    }

    private fun findNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun visit(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (predicate(node)) return node
            for (index in 0 until node.childCount) {
                val found = node.getChild(index)?.let(::visit)
                if (found != null) {
                    node.recycle()
                    return found
                }
            }
            node.recycle()
            return null
        }
        return instrumentation.uiAutomation.rootInActiveWindow?.let(::visit)
    }

    private fun findNodes(predicate: (AccessibilityNodeInfo) -> Boolean): List<AccessibilityNodeInfo> = buildList {
        fun visit(node: AccessibilityNodeInfo) {
            if (predicate(node)) add(AccessibilityNodeInfo.obtain(node))
            for (index in 0 until node.childCount) node.getChild(index)?.let(::visit)
            node.recycle()
        }
        instrumentation.uiAutomation.rootInActiveWindow?.let(::visit)
    }

    private fun awaitCondition(message: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (check()) return
            SystemClock.sleep(100)
        }
        assertTrue(message, check())
    }
}
