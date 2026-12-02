package com.safeloop.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class MotionLocalApiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val repo = Repository(context)

    @Test fun normalWalk() = verify("normal-walk", expectIncident = false)
    @Test fun impactThenStill() = verify("impact-then-still", expectIncident = true)

    private fun verify(id: String, expectIncident: Boolean) {
        val scenario = DeviceMotionScenario.load(id)
        val arguments = InstrumentationRegistry.getArguments()
        val email = requireNotNull(arguments.getString("workerEmail"))
        require(email.endsWith("@motion.test"))
        check(!repo.hasSession) { "Start each scenario with a clean dedicated emulator app" }
        val url = arguments.getString("serverUrl") ?: MotionReplayService.LOCAL_TEST_URL
        require(url == MotionReplayService.LOCAL_TEST_URL)
        repo.serverUrl = url
        val site = UUID.fromString(arguments.getString("siteId")).toString()
        runBlocking { repo.signIn(email, requireNotNull(arguments.getString("workerPassword"))) }
        repo.siteId = site
        val attendance = runBlocking { repo.get("/attendances/today?siteId=$site") }["attendance"] as? Map<*, *>
        check(attendance != null && attendance["checkedOutAt"] == null) { "Test worker has no active shift" }
        val attendanceId = requireNotNull(attendance["id"] as? String)
        repo.prefs.edit().putString("attendanceId", attendanceId).putBoolean("previewMonitoring", false)
            .putString("deviceState", "carried").remove("highRiskTask").commit()

        assertTrue("$id requires an empty fixture", active().isEmpty())
        // Keep the service foreground without the dashboard's incident polling or worker-response UI.
        ActivityScenario.launch(ComponentActivity::class.java).use {
            withInput { input ->
                // 위치 시나리오에서는 감시 서비스가 첫 위치를 서버에 보낼 시간을 준 뒤 재생한다.
                SystemClock.sleep(arguments.getString("warmupMs")?.toLong() ?: 0L)
                val started = SystemClock.elapsedRealtime()
                for ((index, axes) in scenario.samples.withIndex()) {
                    val at = started + index * scenario.stepMs
                    SystemClock.sleep((at - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    instrumentation.runOnMainSync { input.sample(at, axes[0], axes[1], axes[2]) }
                }
                assertTrue("$id service is monitoring", repo.prefs.getBoolean("monitoring", false))
                Log.i("MotionLocalApi", "$id samples=${scenario.samples.size} elapsedMs=${SystemClock.elapsedRealtime() - started} site=$site attendance=$attendanceId")
                if (expectIncident) {
                    val timeout = SystemClock.elapsedRealtime() + 8000
                    while (!repo.prefs.contains("localCallId") && !repo.prefs.getBoolean("signalFailed", false) &&
                        SystemClock.elapsedRealtime() < timeout) SystemClock.sleep(50)
                    val localId = repo.prefs.getString("localCallId", null)
                    assertNotNull("No POST /incidents acknowledgement for ${repo.prefs.getString("localAlert", null)}", localId)
                    val initial = active().single()
                    assertEquals(localId, initial["id"])
                    assertEquals("abnormal_movement", initial["source"])
                    assertEquals("awaiting_worker", initial["status"])
                    assertEquals(attendanceId, initial["attendanceId"])
                    assertNull(initial["workerResponse"])
                    assertTrue((initial["recipients"] as List<*>).isEmpty())
                    val created = Instant.parse(initial["createdAt"] as String)
                    val due = Instant.parse(initial["workerDueAt"] as String)
                    assertEquals(15000L, Duration.between(created, due).toMillis())
                    Log.i("MotionLocalApi", "$id incident=$localId request=${repo.prefs.getString("localAlert", null)} status=awaiting_worker createdAt=$created dueAt=$due")
                    // A late GET can advance deadlines. Let the real Nest scheduler run without that read.
                    SystemClock.sleep(arguments.getString("observeMs")?.toLong() ?: 18000L)
                    assertNull("The app acknowledged its own self-check", repo.prefs.getString("ackAlert", null))
                    Log.i("MotionLocalApi", "$id no-response observation complete incident=$localId")
                } else {
                    SystemClock.sleep(1500)
                    assertNull("Unexpected app signal", repo.prefs.getString("localAlert", null))
                    assertNull("Unexpected queued report", repo.prefs.getString("pendingSignal", null))
                    assertTrue("Normal walking created a visible incident", active().isEmpty())
                    Log.i("MotionLocalApi", "$id activeIncidents=0")
                }
            }
        }
    }

    private fun active(): List<Map<*, *>> {
        val response = runBlocking { repo.get("/incidents/active?siteId=${repo.siteId}") }
        return (response["incidents"] as List<*>).map { it as Map<*, *> }
    }

    private fun withInput(block: (MotionReplayService.Input) -> Unit) {
        val ready = CountDownLatch(1)
        var input: MotionReplayService.Input? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                input = binder as MotionReplayService.Input
                ready.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) {}
            override fun onNullBinding(name: ComponentName) { ready.countDown() }
        }
        val intent = Intent(context, MotionReplayService::class.java)
        check(context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) { "Cannot bind local replay service" }
        try {
            check(ready.await(10, TimeUnit.SECONDS)) { "Timed out waiting for replay service" }
            block(checkNotNull(input) { "Replay service refused non-local or unauthenticated fixture" })
        } finally {
            context.unbindService(connection)
        }
    }
}
