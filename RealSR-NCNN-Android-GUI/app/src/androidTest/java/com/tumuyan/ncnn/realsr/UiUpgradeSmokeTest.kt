package com.tumuyan.ncnn.realsr

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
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
        activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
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
        awaitNode {
            it.isVisibleToUser && it.text?.toString() == context.getString(R.string.home_input_selected)
        }.recycle()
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
        assertDetailsBelowPreview(current, context.getString(R.string.preview_dimensions, 192, 96))

        val completion = "Smoke result completed with actual dimensions"
        instrumentation.runOnMainSync {
            current.showImage(output, "")
            current.taskFeedback = completion
            current.shareEnabled = true
            current.progressText = context.getString(R.string.done)
            current.busy = false
        }
        awaitPreview(current, 384)
        assertDetailsBelowPreview(current, context.getString(R.string.preview_dimensions, 384, 192))
        assertDetailsBelowPreview(current, completion)
        val duplicateDoneNodes = findNodes {
            it.isVisibleToUser && it.text?.toString() == context.getString(R.string.done)
        }
        try {
            assertTrue("Completed progress must not remain in the top app bar", duplicateDoneNodes.isEmpty())
        } finally {
            duplicateDoneNodes.forEach(AccessibilityNodeInfo::recycle)
        }
    }

    @Test
    fun fullscreenComparisonIsReadyOnFirstOpenAndCanBeReopened() {
        val current = requireNotNull(activity)
        awaitAssets(current)
        val root = requireNotNull(workDirectory)
        val input = File(root, "input.png")
        val output = File(root, "output.png")
        writeImage(input, 768, 384)
        writeImage(output, 1536, 768)
        instrumentation.runOnMainSync {
            current.dir = root.absolutePath
            current.hasInput = true
            current.shareEnabled = true
            current.busy = false
            current.taskFeedback = ""
            current.showImage(output, "")
        }
        awaitPreview(current, 1536)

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
        var comparisonContainer: ComparisonPreviewContainer? = null
        awaitCondition("Fullscreen image viewport must use rounded clipping") {
            instrumentation.runOnMainSync {
                comparisonContainer = comparisonContainers(current).singleOrNull()
            }
            comparisonContainer?.let { it.width > 0 && it.height > 0 && it.clipToOutline } == true
        }
        val viewport = requireNotNull(comparisonContainer)
        assertTrue("The image card must keep the output image aspect ratio",
            kotlin.math.abs(viewport.width.toFloat() / viewport.height - 2f) < 0.04f)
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
                instrumentation.waitForIdleSync()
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

    private fun comparisonContainers(current: Activity): List<ComparisonPreviewContainer> = buildList {
        fun collect(view: View) {
            if (view is ComparisonPreviewContainer) add(view)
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
