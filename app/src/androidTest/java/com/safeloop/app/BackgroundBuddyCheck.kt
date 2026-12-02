package com.safeloop.app

import android.app.Notification
import android.app.NotificationManager
import android.app.UiAutomation
import android.content.Intent
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.*
import java.io.File
import java.util.UUID

private fun shell(automation: UiAutomation, command: String) {
    ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes() }
}

private fun until(label: String, timeoutMs: Long = 10_000, ready: () -> Boolean) {
    val deadline = SystemClock.elapsedRealtime() + timeoutMs
    while (!ready()) {
        check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for $label" }
        SystemClock.sleep(100)
    }
}

private fun descendants(root: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
    yield(root)
    for (index in 0 until root.childCount) root.getChild(index)?.let { yieldAll(descendants(it)) }
}

private fun tapNotification(automation: UiAutomation, title: String, files: File) {
    val info = automation.serviceInfo
    val previous = info.flags
    info.flags = previous or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
        AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
    automation.serviceInfo = info
    var visible = ""
    try {
        shell(automation, "cmd statusbar expand-notifications")
        until("visible notification in Android shade") {
            val roots = (automation.windows.mapNotNull { it.root } + listOfNotNull(automation.rootInActiveWindow))
            val nodes = roots.filter { it.packageName?.toString() == "com.android.systemui" }
                .flatMap { descendants(it).filter { node -> node.isVisibleToUser }.toList() }
            visible = "packages=${roots.map { it.packageName }} labels=" + nodes.mapNotNull {
                it.text?.toString() ?: it.contentDescription?.toString()
            }.distinct().take(100)
            val label = nodes.firstOrNull { it.text?.contains(title) == true || it.contentDescription?.contains(title) == true }
                ?: return@until false
            val bounds = Rect().also(label::getBoundsInScreen)
            if (bounds.isEmpty) return@until false
            shell(automation, "input tap ${bounds.centerX()} ${bounds.centerY()}")
            Log.i("MotionBuddy", "Tapped visible SystemUI notification title='$title' bounds=$bounds")
            true
        }
    } catch (error: Throwable) {
        Log.e("MotionBuddy", visible)
        automation.takeScreenshot()?.let { bitmap ->
            File(files, "failed-shade.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        throw error
    } finally {
        info.flags = previous
        automation.serviceInfo = info
    }
}

internal fun verifyBackgroundBuddy(
    ui: ComposeTestRule, case: String, site: String, buddy: String, worker: String
) {
    // A notification tap may open a second activity. Own both lifecycles instead of tracking one ActivityScenario.
    val instrument = InstrumentationRegistry.getInstrumentation()
    val launch = Intent(instrument.targetContext, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    val original = instrument.startActivitySync(launch) as MainActivity
    try {
        ui.waitUntil(35_000) {
            var synced = false
            instrument.runOnMainSync {
                val state = ViewModelProvider(original)[WorkerController::class.java].state
                synced = state.uid == buddy && state.siteId == site && state.lastSyncedAt != null &&
                    !state.preview && state.currentShift != null && state.activeCalls.isEmpty() && state.connectionProblem == null
            }
            synced
        }
        ui.onNodeWithText("근무 중").assertIsDisplayed()
        checkNotification(ui, original, case, site, buddy, worker)
    } finally {
        instrument.runOnMainSync {
            val activities = ActivityLifecycleMonitorRegistry.getInstance()
            val openStages = listOf(Stage.CREATED, Stage.STARTED, Stage.RESUMED, Stage.PAUSED, Stage.STOPPED)
            openStages.flatMap { activities.getActivitiesInStage(it) }.filterIsInstance<MainActivity>()
                .distinct().forEach { it.finish() }
        }
        instrument.waitForIdleSync()
    }
}

private fun checkNotification(
    ui: ComposeTestRule, original: MainActivity, case: String, site: String, buddy: String, worker: String
) {
    val instrument = InstrumentationRegistry.getInstrumentation()
    val context = instrument.targetContext
    val systemUi = instrument.uiAutomation
    val notifications = context.getSystemService(NotificationManager::class.java)
    val title = "동료 안전 확인 요청"
    fun invitations() = notifications.activeNotifications.filter {
        it.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == title
    }
    fun stopped(): Boolean {
        var result = false
        instrument.runOnMainSync { result = original.lifecycle.currentState == Lifecycle.State.CREATED }
        return result
    }
    shell(systemUi, "input keyevent KEYCODE_HOME")
    until("buddy activity to stop") { stopped() }
    assertTrue(invitations().isEmpty())
    Log.i("MotionBuddy", "READY $case buddy=$buddy worker=$worker site=$site activity=stopped")
    if (case == "normal-walk") {
        val done = File(context.filesDir, "motion-worker-done")
        var observedDone: Long? = null
        until("worker completion and negative notification observation", 100_000) {
            assertTrue("Buddy activity unexpectedly foregrounded", stopped())
            assertTrue("Unexpected peer notification", invitations().isEmpty())
            if (observedDone == null && done.exists()) observedDone = SystemClock.elapsedRealtime()
            observedDone?.let { SystemClock.elapsedRealtime() - it >= 15_000 } ?: false
        }
        Log.i("MotionBuddy", "$case activity=stopped invitations=0 postWorkerMs=${SystemClock.elapsedRealtime() - checkNotNull(observedDone)}")
        return
    }

    // The host only supplies real local outbox IDs; no test-only endpoint is added to the app.
    var ids: List<String> = emptyList()
    until("local buddy alert outbox row", 100_000) {
        val file = context.filesDir.listFiles()?.singleOrNull { it.name.startsWith("motion-alert.") }
        if (file != null) ids = file.name.removePrefix("motion-alert.").split(".")
        file != null
    }
    require(ids.size == 2)
    val incidentId = UUID.fromString(ids[0]).toString()
    val eventId = UUID.fromString(ids[1]).toString()
    assertTrue("Buddy activity foregrounded before injection", stopped())
    context.handleSafetyPush(mapOf("siteId" to site, "recipientId" to buddy, "incidentId" to incidentId,
        "eventId" to eventId, "type" to "incident_alert"))
    until("Android invitation notification") { invitations().isNotEmpty() }
    assertEquals(incidentId.hashCode(), invitations().single().id)
    assertTrue("Buddy activity foregrounded before tap", stopped())
    tapNotification(systemUi, title, context.filesDir)
    lateinit var opened: MainActivity
    until("MainActivity resumed with the tapped notification") {
        var ready = false
        instrument.runOnMainSync {
            val resumed = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>().singleOrNull()
            if (resumed?.intent?.getStringExtra("callId") == incidentId) {
                opened = resumed
                ready = true
            }
        }
        ready
    }
    instrument.runOnMainSync {
        assertEquals(eventId, opened.intent.getStringExtra("eventId"))
        assertEquals(buddy, opened.intent.getStringExtra("recipientId"))
        assertEquals(site, opened.intent.getStringExtra("siteId"))
    }
    val accept = ui.onNodeWithText("확인하러 갈게요")
    ui.waitUntil(15_000) { runCatching { accept.fetchSemanticsNode() }.isSuccess }
    accept.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
    ui.waitUntil(15_000) {
        var matched = false
        instrument.runOnMainSync {
            val call = ViewModelProvider(opened)[WorkerController::class.java].state.activeCalls.singleOrNull()
            matched = call?.id == incidentId && call.subject == worker && call.serverStatus == "responding" && call.acceptedBy == buddy
        }
        matched
    }
    ui.onNodeWithText("도착했어요").performScrollTo().assertIsDisplayed()
    Log.i("MotionBuddy", "$case activityBeforeDelivery=stopped source=local_outbox title='$title' systemShadeTapped=true incident=$incidentId event=$eventId responder=$buddy status=responding")
}
