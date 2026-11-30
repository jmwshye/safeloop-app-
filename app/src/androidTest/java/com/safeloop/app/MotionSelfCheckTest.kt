package com.safeloop.app

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class MotionSelfCheckTest {
    @get:Rule val ui = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val dialogTitle = "강한 충격이\n감지되었어요"

    @Test fun normalWalk() = verify("normal-walk")
    @Test fun impactThenStill() = verify("impact-then-still")

    private fun verify(id: String) {
        val (stepMs, samples, expected) = DeviceMotionScenario.load(id)
        check(!Repository(context).hasSession) { "Use a clean, local preview emulator for motion replay" }
        val prefs = context.getSharedPreferences("safeloop", Context.MODE_PRIVATE)
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            val previousCalls = mutableSetOf<String>()
            screen.onActivity { activity ->
                val controller = ViewModelProvider(activity)[WorkerController::class.java]
                check(controller.state.preview && controller.state.selfCall == null && !controller.state.monitoring)
                controller.finishOnboarding()
                if (controller.state.currentShift == null) controller.checkIn()
                previousCalls.addAll(controller.state.calls.map { it.id })
                prefs.edit().putBoolean("previewMonitoring", true).apply()
                check(!prefs.contains("highRiskTask"))
            }
            ui.onNodeWithText("안전고리").assertIsDisplayed()
            assertTrue("$id started with a dialog", dialogNodes().isEmpty())
            assertNull("$id started with a self-check notification", selfNotification(manager))

            val alertIds = mutableListOf<String>()
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { store, key ->
                if (key == "localAlert") store.getString(key, null)?.let { alertIds.add(it) }
            }
            val ready = CountDownLatch(1)
            lateinit var input: MotionReplayService.Input
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    input = binder as MotionReplayService.Input
                    ready.countDown()
                }
                override fun onServiceDisconnected(name: ComponentName) {}
            }
            val intent = Intent(context, MotionReplayService::class.java)
            assertTrue("$id failed to bind replay input", context.bindService(intent, connection, Context.BIND_AUTO_CREATE))
            try {
                assertTrue("$id timed out connecting replay input", ready.await(10, TimeUnit.SECONDS))
                prefs.registerOnSharedPreferenceChangeListener(listener)
                val visibleIds = mutableSetOf<Int>()
                val handler = Handler(Looper.getMainLooper())
                val replayToken = Any()
                val sent = AtomicInteger()
                val error = AtomicReference<Exception?>()
                // Android dispatches at real speed, while each sample retains its original measurement offset.
                val startAt = SystemClock.uptimeMillis() + 100
                val measuredAt = SystemClock.elapsedRealtime() + 100
                try {
                    samples.forEachIndexed { index, axes ->
                        val offset = index * stepMs
                        handler.postAtTime({
                            try {
                                input.sample(measuredAt + offset, axes[0], axes[1], axes[2])
                                sent.incrementAndGet()
                            } catch (e: Exception) {
                                error.compareAndSet(null, e)
                            }
                        }, replayToken, startAt + offset)
                    }
                    val endAt = startAt + samples.lastIndex * stepMs
                    do {
                        visibleIds.addAll(dialogNodes())
                        error.get()?.let { throw AssertionError("$id input failed after ${sent.get()} samples", it) }
                        SystemClock.sleep(40)
                    } while (SystemClock.uptimeMillis() < endAt + 700 ||
                        (expected > 0 && visibleIds.isEmpty() && SystemClock.uptimeMillis() < endAt + 5000))
                    assertEquals("$id samples delivered", samples.size, sent.get())
                } finally {
                    handler.removeCallbacksAndMessages(replayToken)
                }
                val calls = WorkerStorage(context).load().calls.filter { it.id !in previousCalls }
                val issuedIds = mutableListOf<String>()
                instrumentation.runOnMainSync { issuedIds.addAll(alertIds) }
                val notificationBody = selfNotification(manager)?.extras?.getCharSequence(Notification.EXTRA_TEXT)
                val detail = "$id samples=${sent.get()} alerts=$issuedIds calls=${calls.map { it.id }} " +
                    "dialogCount=${visibleIds.size} notification=$notificationBody"
                Log.i("MotionSelfCheck", detail)
                assertEquals(detail, expected, issuedIds.size)
                assertEquals(detail, expected, calls.size)
                assertEquals(detail, issuedIds.toSet(), calls.map { it.id }.toSet())
                assertEquals(detail, expected, visibleIds.size)
                if (expected > 0) {
                    assertEquals(detail, issuedIds.single(), prefs.getString("previewProcessed", null))
                    assertTrue(detail, notificationBody?.contains("15초 안에 확인") == true)
                    ui.onNodeWithText(dialogTitle).assertIsDisplayed()
                    ui.onNodeWithText("괜찮아요").assertIsDisplayed().performClick()
                    ui.waitUntil(4000) { dialogNodes().isEmpty() && selfNotification(manager) == null }
                    assertEquals(detail, issuedIds.single(), prefs.getString("ackAlert", null))
                    val until = SystemClock.uptimeMillis() + 750
                    do {
                        assertTrue("$id opened a second dialog after answering", dialogNodes().isEmpty())
                        SystemClock.sleep(40)
                    } while (SystemClock.uptimeMillis() < until)
                    instrumentation.runOnMainSync { assertEquals("$id started another alert after answering", issuedIds, alertIds) }
                } else {
                    assertNull(detail, selfNotification(manager))
                }
            } finally {
                prefs.unregisterOnSharedPreferenceChangeListener(listener)
                context.unbindService(connection)
            }
        }
    }

    // A recomposed countdown keeps its title node. Opening a new dialog creates a new node.
    private fun dialogNodes() = ui.onAllNodesWithText(dialogTitle).fetchSemanticsNodes().map { it.id }
    private fun selfNotification(manager: NotificationManager) =
        manager.activeNotifications.firstOrNull { it.id == 103 }?.notification
}
