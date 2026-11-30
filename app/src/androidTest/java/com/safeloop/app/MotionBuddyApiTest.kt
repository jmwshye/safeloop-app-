package com.safeloop.app

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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

@RunWith(AndroidJUnit4::class)
class MotionBuddyApiTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val callLabel = "동료 확인 요청"

    @Test fun normalWalk() = verify("normal-walk")
    @Test fun impactThenStill() = verify("impact-then-still")

    private fun verify(case: String) {
        val args = InstrumentationRegistry.getArguments()
        val site = UUID.fromString(args.getString("siteId")).toString()
        val buddy = UUID.fromString(args.getString("buddyId")).toString()
        val worker = UUID.fromString(args.getString("workerId")).toString()
        val email = requireNotNull(args.getString("buddyEmail"))
        require(email.endsWith("@motion.test") && buddy != worker)
        val repo = Repository(context)
        check(!repo.hasSession) { "Buddy emulator needs clean fixture data" }
        repo.serverUrl = MotionReplayService.LOCAL_TEST_URL
        runBlocking { repo.signIn(email, requireNotNull(args.getString("buddyPassword"))) }
        assertEquals(buddy, repo.currentUser?.uid)
        repo.siteId = site
        // Start the app as a returning worker. MainActivity starts its normal foreground polling.
        context.getSharedPreferences("worker-session", Context.MODE_PRIVATE).edit()
            .putBoolean("hasStarted", true).putBoolean("connected", true).commit()
        if (args.getString("delivery") == "background") {
            verifyBackgroundBuddy(ui, case, site, buddy, worker)
            return
        }
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            fun state(): WorkerState {
                lateinit var latest: WorkerState
                screen.onActivity { latest = ViewModelProvider(it)[WorkerController::class.java].state }
                return latest
            }
            ui.waitUntil(35_000) { state().lastSyncedAt != null }
            val initial = state()
            assertEquals(buddy, initial.uid)
            assertEquals(site, initial.siteId)
            assertNotNull(initial.currentShift)
            assertFalse(initial.preview)
            assertNull(initial.connectionProblem)
            assertTrue(initial.activeCalls.isEmpty())
            ui.onNodeWithText("근무 중").assertIsDisplayed()
            assertTrue(ui.onAllNodesWithText(callLabel).fetchSemanticsNodes().isEmpty())
            Log.i("MotionBuddy", "READY $case buddy=$buddy worker=$worker site=$site")

            if (case == "normal-walk") {
                val workerDone = File(context.filesDir, "motion-worker-done")
                val timeout = SystemClock.elapsedRealtime() + 100_000
                var workerDoneAt: Long? = null
                var syncedAtCompletion: Long? = null
                var polls = 0
                var lastSync = checkNotNull(initial.lastSyncedAt)
                while (true) {
                    val current = state()
                    assertNull("Buddy dashboard lost its connection", current.connectionProblem)
                    assertTrue("Unexpected buddy call: ${current.activeCalls}", current.activeCalls.isEmpty())
                    assertTrue("Unexpected call card", ui.onAllNodesWithText(callLabel).fetchSemanticsNodes().isEmpty())
                    val now = SystemClock.elapsedRealtime()
                    val synced = checkNotNull(current.lastSyncedAt)
                    if (synced > lastSync) { polls++; lastSync = synced }
                    if (workerDoneAt == null && workerDone.exists()) {
                        workerDoneAt = now
                        syncedAtCompletion = synced
                    }
                    if (workerDoneAt != null && now - workerDoneAt >= 15_000 && synced > checkNotNull(syncedAtCompletion)) break
                    check(now < timeout) { "No worker completion or subsequent dashboard sync; polls=$polls" }
                    SystemClock.sleep(150)
                }
                Log.i("MotionBuddy", "$case buddy=$buddy homeCards=0 activeCalls=0 polls=$polls postWorkerMs=${SystemClock.elapsedRealtime() - checkNotNull(workerDoneAt)}")
                return
            }

            ui.waitUntil(100_000) { ui.onAllNodesWithText(callLabel).fetchSemanticsNodes().isNotEmpty() }
            val call = state().activeCalls.single()
            assertEquals(worker, call.subject)
            assertEquals("calling", call.serverStatus)
            assertEquals(null, call.acceptedBy)
            assertTrue(call.recipients.any { it.id == buddy && it.role == "buddy" })
            ui.onNodeWithText(callLabel).assertIsDisplayed().performClick()
            val accept = ui.onNodeWithText("확인하러 갈게요")
            accept.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            ui.waitUntil(15_000) {
                state().activeCalls.singleOrNull { it.id == call.id }?.let {
                    it.serverStatus == "responding" && it.acceptedBy == buddy
                } == true
            }
            ui.onNodeWithText("도착했어요").performScrollTo().assertIsDisplayed()
            Log.i("MotionBuddy", "$case homeCards=1 source=foreground_poll screen=오늘 card='$callLabel' button='확인하러 갈게요' incident=${call.id} responder=$buddy status=responding")
        }
    }
}
