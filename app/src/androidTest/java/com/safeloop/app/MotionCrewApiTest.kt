package com.safeloop.app

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * 여러 대 검사에서 동료 폰 한 대가 하는 일. 실제 감시 서비스로 자기 위치를 보내고,
 * 호출이 오면 맡은 행동(거절·수락)을 화면에서 하거나, 끝까지 호출이 오지 않는지 지켜본다.
 */
@RunWith(AndroidJUnit4::class)
class MotionCrewApiTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val callLabel = "동료 확인 요청"

    @Test fun colleague() {
        val args = InstrumentationRegistry.getArguments()
        val site = UUID.fromString(args.getString("siteId")).toString()
        val me = UUID.fromString(args.getString("userId")).toString()
        val worker = UUID.fromString(args.getString("workerId")).toString()
        val who = requireNotNull(args.getString("who"))
        val action = requireNotNull(args.getString("action"))
        require(action in setOf("decline", "accept", "idle"))
        val email = requireNotNull(args.getString("email"))
        require(email.endsWith("@motion.test") && me != worker)
        val repo = Repository(context)
        check(!repo.hasSession) { "Crew emulator needs clean fixture data" }
        repo.serverUrl = MotionReplayService.LOCAL_TEST_URL
        runBlocking { repo.signIn(email, requireNotNull(args.getString("password"))) }
        assertEquals(me, repo.currentUser?.uid)
        repo.siteId = site
        val attendance = runBlocking { repo.get("/attendances/today?siteId=$site") }["attendance"] as? Map<*, *>
        val attendanceId = requireNotNull(attendance?.get("id") as? String) { "$who has no active shift" }
        repo.prefs.edit().putString("attendanceId", attendanceId).putBoolean("previewMonitoring", false)
            .putString("deviceState", "carried").remove("highRiskTask").commit()
        context.getSharedPreferences("worker-session", Context.MODE_PRIVATE).edit()
            .putBoolean("hasStarted", true).putBoolean("connected", true).commit()
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            fun state(): WorkerState {
                lateinit var latest: WorkerState
                screen.onActivity { latest = ViewModelProvider(it)[WorkerController::class.java].state }
                return latest
            }
            ui.waitUntil(35_000) { state().lastSyncedAt != null }
            assertEquals(me, state().uid)
            assertNotNull(state().currentShift)
            assertTrue(state().activeCalls.isEmpty())
            // 실제 감시 서비스를 켠다. 에뮬레이터 가속도는 정지 상태라 이 폰에서는 사건이 생기지 않는다.
            ContextCompat.startForegroundService(context, Intent(context, SafetyService::class.java))
            ui.waitUntil(10_000) { repo.prefs.getBoolean("monitoring", false) }
            Log.i("MotionCrew", "READY who=$who action=$action user=$me attendance=$attendanceId")

            if (action == "idle") {
                val done = File(context.filesDir, "crew-done")
                val timeout = SystemClock.elapsedRealtime() + 150_000
                var invited = false
                while (!done.exists()) {
                    check(SystemClock.elapsedRealtime() < timeout) { "No completion signal for $who" }
                    val calls = state().activeCalls
                    if (calls.any { call -> call.recipients.any { it.id == me } }) invited = true
                    assertTrue("Unexpected call card on $who", ui.onAllNodesWithText(callLabel).fetchSemanticsNodes().isEmpty())
                    SystemClock.sleep(200)
                }
                assertFalse("$who was invited", invited)
                Log.i("MotionCrew", "DONE who=$who action=idle invited=false callCards=0 monitoring=${repo.prefs.getBoolean("monitoring", false)}")
                return
            }

            ui.waitUntil(120_000) { ui.onAllNodesWithText(callLabel).fetchSemanticsNodes().isNotEmpty() }
            val call = state().activeCalls.single()
            assertEquals(worker, call.subject)
            assertEquals("calling", call.serverStatus)
            val mine = call.recipients.single { it.id == me }
            ui.onNodeWithText(callLabel).assertIsDisplayed().performClick()
            if (action == "decline") {
                ui.onNodeWithText("지금 갈 수 없어요").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
                SystemClock.sleep(3000)
                Log.i("MotionCrew", "DONE who=$who action=decline role=${mine.role} incident=${call.id} button='지금 갈 수 없어요'")
                return
            }
            ui.onNodeWithText("확인하러 갈게요").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            ui.waitUntil(15_000) {
                state().activeCalls.singleOrNull { it.id == call.id }?.let { it.serverStatus == "responding" && it.acceptedBy == me } == true
            }
            ui.onNodeWithText("도착했어요").performScrollTo().assertIsDisplayed()
            Log.i("MotionCrew", "DONE who=$who action=accept role=${mine.role} incident=${call.id} status=responding")
        }
    }
}
