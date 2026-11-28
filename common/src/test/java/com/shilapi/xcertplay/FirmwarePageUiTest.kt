package com.shilapi.xcertplay

import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import com.shilapi.xcertplay.carhop.CarBluetoothHop
import com.shilapi.xcertplay.carhop.CarBluetoothHops
import com.shilapi.xcertplay.carhop.CarBluetoothMaintenance
import com.shilapi.xcertplay.carhop.CarBluetoothMaintenanceStatus
import com.shilapi.xcertplay.carhop.CarBluetoothPhone
import com.shilapi.xcertplay.host.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import java.time.Duration

/**
 * A write to the head unit's `/system` takes the whole screen until it is over.
 *
 * Three things are locked in here, and they are the three the page exists for. It opens onto a write
 * already under way — the script belongs to the head unit, so it goes on running whether or not this
 * app is alive, and opening the app onto one is an ordinary way to arrive. It has no way off it while
 * the write lasts, because the header's two controls would both take the driver somewhere that cannot
 * show them what is happening. And it lets them go once the operation has ended, including when it
 * ended without reporting anything — which is the one ending that needs words, because nothing is
 * running and nothing said how it stopped.
 *
 * The steps are drawn in three states rather than two, and that is the other half of what this pins:
 * an install that had completed used to look exactly like one that had not started.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "en")
class FirmwarePageUiTest {
    private val hop = FirmwareHop()

    /**
     * This build has this hop, and this package has the bucket the firmware card lives in.
     *
     * The bucket is pinned rather than read for the reason [com.shilapi.xcertplay.ExperimentalFeatures]
     * gives: a unit test cannot rebuild the package around itself. An official package has no bucket,
     * and therefore no card and no waiting page -- [anOfficialPackageHasNoFirmwareCardAtAll] says that
     * by switching the pin off.
     */
    @Before fun thisBuildHasThisHop() {
        CarBluetoothHops.override(hop)
        ExperimentalFeatures.override(true)
    }

    @After fun giveTheBuildItsOwnAnswerBack() {
        // The maintenance paths this class drives run on background threads and land back on the main
        // looper; a round that outlives its test would otherwise write its answer into
        // [DeviceConnectionSupport]'s vendor-hop cache after the next test's reset has already run.
        // Drain the queue while this sandbox still owns it, then expire the cache outright.
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(50)
        shadowOf(Looper.getMainLooper()).idle()
        runCatching {
            DeviceConnectionSupport::class.java
                .getDeclaredField("vendorHopProbeAt")
                .apply { isAccessible = true }
                .set(null, Long.MIN_VALUE / 2)
        }
        CarBluetoothHops.resetOverride()
        ExperimentalFeatures.resetOverride()
    }

    private val heading = "Changing the head unit's firmware"

    private val interrupted = "This write never reported an outcome — the script was probably interrupted."

    private fun open(page: String): DiPlayActivity {
        val intent = Intent(RuntimeEnvironment.getApplication(), DiPlayActivity::class.java)
            .putExtra("page", page)
        return Robolectric.buildActivity(DiPlayActivity::class.java, intent).setup().get()
    }

    private fun allViews(activity: DiPlayActivity): List<View> {
        val found = mutableListOf<View>()
        fun walk(view: View) {
            found += view
            if (view is ViewGroup) for (index in 0 until view.childCount) walk(view.getChildAt(index))
        }
        walk(activity.findViewById(android.R.id.content))
        return found
    }

    private inline fun <reified T : View> views(activity: DiPlayActivity): List<T> =
        allViews(activity).filterIsInstance<T>()

    private fun texts(activity: DiPlayActivity) =
        views<TextView>(activity).mapNotNull { it.text?.toString() }.filter { it.isNotBlank() }

    private fun buttonLabels(activity: DiPlayActivity) =
        views<Button>(activity).mapNotNull { it.text?.toString() }

    /**
     * Lets the page's own round trip finish, and the clock the watch runs on with it.
     *
     * The card is asked for off the main thread, so nothing is on the screen until that answer comes
     * back; and the watch that keeps it current is a delayed post, which a paused looper only runs
     * once its clock is moved. Both have to happen before anything here can be read.
     */
    private fun settle(activity: DiPlayActivity, until: () -> Boolean): List<String> {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
            if (until()) break
            Thread.sleep(20)
        }
        return texts(activity)
    }

    private fun settled(activity: DiPlayActivity) = settle(activity) { heading in texts(activity) }

    /**
     * Opening onto a write already under way lands on the page that waits for it.
     *
     * Without this the driver arrives on the home page with nothing to say a script is writing to
     * `/system`, and the only thing that would tell them is a card three taps away.
     */
    @Test fun openingOntoAWriteUnderWayLandsOnThePageThatWaitsForIt() {
        hop.running = true
        hop.status = CarBluetoothMaintenanceStatus.RUNNING
        hop.currentStep = 5
        assertTrue("the waiting page is what opens", heading in texts(open("home")))
    }

    /**
     * And it has no way off it.
     *
     * Both header controls would take the driver somewhere that cannot show them what is happening,
     * and the second of them out of the app — which would not even stop the write, because the script
     * is the head unit's and not this process's child. So the page draws neither, and there is nothing
     * else on it to press: no cancel, because the moment the script may be inside is one where the
     * only dangerous thing left is being interrupted.
     */
    @Test fun theWaitingPageHasNoWayOffIt() {
        hop.running = true
        hop.status = CarBluetoothMaintenanceStatus.RUNNING
        hop.currentStep = 5
        val activity = open("home")
        settled(activity)
        assertTrue("nothing at all to press", buttonLabels(activity).isEmpty())
    }

    /** The back key is not a way off it either, while the write is running. */
    @Test fun backDoesNotLeaveTheWaitingPageWhileItRuns() {
        hop.running = true
        hop.status = CarBluetoothMaintenanceStatus.RUNNING
        hop.currentStep = 5
        val activity = open("home")
        activity.onBackPressedDispatcher.onBackPressed()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("still on the waiting page", heading in texts(activity))
        assertFalse("and the app is not on its way out", activity.isFinishing)
    }

    /**
     * A second tap on the app icon does not take the driver off the page either.
     *
     * The activity is `singleTop` with a launcher filter, so that second tap arrives as an intent
     * that names no page — and the default is the home page, with the back key unswallowed along with
     * it. The watch would put them back within a beat, which is the page flickering away and back
     * under their hands; refusing the intent is what the lock is for.
     */
    @Test fun aSecondTapOnTheIconDoesNotLeaveTheWaitingPage() {
        hop.running = true
        hop.status = CarBluetoothMaintenanceStatus.RUNNING
        hop.currentStep = 5
        val controller = Robolectric.buildActivity(
            DiPlayActivity::class.java,
            Intent(RuntimeEnvironment.getApplication(), DiPlayActivity::class.java)
                .putExtra("page", "firmware"),
        ).setup()
        val activity = controller.get()
        settled(activity)

        // Read before the looper is idled, and that is the whole point of the test: the watch puts the
        // page back within a beat either way, so an assertion made after it has run cannot tell the
        // two apart. What is being pinned is that the driver never sees the other page at all.
        controller.newIntent(Intent(RuntimeEnvironment.getApplication(), DiPlayActivity::class.java))

        assertTrue("still on the waiting page", heading in texts(activity))
    }

    /**
     * Once it is over the page says so and lets the driver go.
     *
     * The operation ends on the head unit, not here, so this is the transition that matters: the page
     * has to follow it from the hop's own state rather than from having been the one that started it.
     */
    @Test fun aFinishedWriteSaysSoAndOffersTheWayOut() {
        hop.running = true
        hop.status = CarBluetoothMaintenanceStatus.RUNNING
        hop.currentStep = 5
        val activity = open("home")

        hop.running = false
        hop.status = CarBluetoothMaintenanceStatus.DONE
        hop.currentStep = STEPS.lastIndex

        val shown = settle(activity) { "Done" in texts(activity) }
        assertTrue("the ending is said", "Done" in shown)
        assertTrue("and there is a way out", "Back" in buttonLabels(activity))
    }

    /**
     * An operation that never reported is the ending that needs words.
     *
     * Nothing is running and nothing said how it ended: the script was killed, or the head unit
     * restarted underneath it. The page says so, says what the only certain way to stop it is, and
     * lets the driver go rather than holding the screen on a wait that is never coming back.
     */
    @Test fun anInterruptedWriteSaysSoAndOffersTheWayOut() {
        hop.running = false
        hop.status = CarBluetoothMaintenanceStatus.INTERRUPTED
        hop.currentStep = 5
        // The route here is the page itself: this is where the driver was standing when the script
        // stopped reporting, and where the watchdog hands the screen back to them.
        val activity = open("firmware")
        val shown = settle(activity) { interrupted in texts(activity) }
        assertTrue("what happened is said", interrupted in shown)
        assertTrue(
            "and what it would take to be sure",
            shown.any { it.startsWith("Restarting the head unit is the only way") },
        )
        assertTrue("and there is a way out", "Back" in buttonLabels(activity))
    }

    /**
     * Every step of a finished operation is marked done, not just the last one.
     *
     * This is the shape the page could not draw before: `COMPLETED` was reported at the last step, and
     * a step the operation had finished was drawn the same as one it had not reached. An install that
     * had completed came out as one line lit and every line before it grey — indistinguishable from an
     * install that never started.
     */
    @Test fun aFinishedWriteTicksEveryStep() {
        hop.running = false
        hop.status = CarBluetoothMaintenanceStatus.DONE
        hop.currentStep = STEPS.lastIndex
        val activity = open("firmware")
        val shown = settle(activity) { texts(activity).count { it.startsWith("✓") } == STEPS.size }
        assertEquals("every step is marked done", STEPS.size, shown.count { it.startsWith("✓") })
    }

    /**
     * A step the operation did not get past is where it stopped, and everything before it is done.
     *
     * The failure lands on the step that caused it rather than on a line of its own, which is what the
     * hop's `currentStep` means — so the tick has to stop there too, or a failure would be drawn as
     * though the operation had finished.
     */
    @Test fun aFailedWriteTicksWhatItGotThroughAndStopsThere() {
        hop.running = false
        hop.status = CarBluetoothMaintenanceStatus.FAILED
        hop.currentStep = 2
        hop.detail = "remount-rw-failed"
        val activity = open("firmware")
        val shown = settle(activity) { "remount-rw-failed" in texts(activity) }
        assertEquals("the two it finished are ticked", 2, shown.count { it.startsWith("✓") })
        assertTrue("and the step it stopped at is named as it is", STEPS[2] in shown)
        assertFalse("with nothing ticked past it", "✓  ${STEPS[2]}" in shown)
        assertTrue("and the reason is the script's own word", "remount-rw-failed" in shown)
    }

    /**
     * The whole card is a local-package feature, and an official package has none of it.
     *
     * It used to be in System settings with only its permanent install hidden in an official
     * package, which made one card mean two things depending on how the package was built. Where the
     * card is now is the answer: the bucket that exists only in a local package. An official package
     * therefore offers no write to `/system`, and no payload swap or restore either — those two do
     * not touch `/system`, but they act on the firmware the bucket is here to change, and the page
     * that shows a write in progress is drawn by the same bucket.
     */
    @Test fun anOfficialPackageHasNoFirmwareCardAtAll() {
        ExperimentalFeatures.override(false)
        val activity = open("system")
        val shown = settle(activity) { "System settings" in texts(activity) }
        assertFalse("no firmware card", "Head unit firmware" in shown)
        val labels = buttonLabels(activity)
        assertFalse("no write to /system", "Install the patched firmware" in labels)
        assertFalse("and none of what acts on the firmware", "Use the new payload" in labels || "Put the head unit's own firmware back" in labels)
    }

    /** The local package is the one with the bucket, and it offers every action the hop has. */
    @Test fun theLocalPackageOffersThePermanentInstall() {
        ExperimentalFeatures.override(true)
        val activity = open("settings")
        settle(activity) { "Head unit firmware" in texts(activity) }
        val labels = buttonLabels(activity)
        assertTrue("the write is on offer", "Install the patched firmware" in labels)
        assertTrue("so is the payload swap", "Use the new payload" in labels)
        assertTrue("and the way back out", "Put the head unit's own firmware back" in labels)
    }

    /**
     * Back is not a way off it either, from the bucket's own route.
     *
     * The waiting page follows an operation wherever it was started from, so it reappears the moment
     * the hop still reports one running — and a driver who pressed back would be looking at a page
     * that says nothing about the write. The only way off is the write ending.
     */
    @Test fun backOffTheWaitingPageLandsBackOnItWhileItRuns() {
        hop.running = true
        hop.status = CarBluetoothMaintenanceStatus.RUNNING
        hop.currentStep = 3
        val activity = open("settings")
        settle(activity) { heading in texts(activity) }

        activity.onBackPressedDispatcher.onBackPressed()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("still on the waiting page", heading in texts(activity))
        assertFalse("and the app is not on its way out", activity.isFinishing)
    }

    /** The takeover row's pill, found beside its own title rather than by its text alone. */
    private fun takeoverPill(activity: DiPlayActivity): TextView? {
        val title = activity.getString(R.string.permanent_takeover_title)
        // Title sits in a text column; the pill is its sibling one level up, in the row itself.
        val column = views<TextView>(activity).firstOrNull { it.text == title }?.parent as? ViewGroup
            ?: return null
        val line = column.parent as? ViewGroup ?: return null
        return (0 until line.childCount).map { line.getChildAt(it) }
            .filterIsInstance<TextView>()
            .firstOrNull {
                it.text == activity.getString(R.string.switch_on) ||
                    it.text == activity.getString(R.string.switch_off)
            }
    }

    /**
     * Turning the takeover on asks the install action's question first, and only an accepted answer
     * saves the preference and starts the write.
     */
    @Test fun turningTheTakeoverOnAsksBeforeItWritesAndSavesOnlyOnYes() {
        val activity = open("settings")
        settled(activity)

        val pill = takeoverPill(activity)
        assertNotNull("the takeover row is on the firmware card", pill)
        assertEquals(activity.getString(R.string.switch_off), pill!!.text.toString())

        pill.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val question = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull("the install confirmation is shown first", question)
        assertTrue(
            "the question is the install action's own words",
            shadowOf(question!!).message.toString().contains("/system/bin/gocsdk"),
        )

        question.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("a cancelled answer starts nothing", hop.lastActionId)
        assertFalse(
            "and saves nothing",
            AirPlayPersistence.loadPermanentHopPreferred(RuntimeEnvironment.getApplication()),
        )

        pill.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        ShadowAlertDialog.getLatestAlertDialog()
            .getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        settle(activity) { hop.lastActionId != null }
        assertEquals("install", hop.lastActionId)
        assertTrue(
            "the preference is kept once accepted",
            AirPlayPersistence.loadPermanentHopPreferred(RuntimeEnvironment.getApplication()),
        )
    }

    /** Turning the takeover off runs the restore action, through its own confirmation. */
    @Test fun turningTheTakeoverOffPutsTheOriginalBackThroughItsOwnConfirmation() {
        AirPlayPersistence.savePermanentHopPreferred(RuntimeEnvironment.getApplication(), true)
        val activity = open("settings")
        settled(activity)

        val pill = takeoverPill(activity)
        assertNotNull(pill)
        assertEquals(activity.getString(R.string.switch_on), pill!!.text.toString())

        pill.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val question = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull(question)
        assertTrue(
            "the question is the restore action's own words",
            shadowOf(question!!).message.toString().contains("copy taken before the first install"),
        )

       question.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
       settle(activity) { hop.lastActionId != null }
       assertEquals("restore", hop.lastActionId)
       assertFalse(
           "and the preference goes with it",
           AirPlayPersistence.loadPermanentHopPreferred(RuntimeEnvironment.getApplication()),
       )
    }

    /** A hop whose one operation is the one under test, answering from fields the test sets. */
    private class FirmwareHop : CarBluetoothHop {
        @Volatile var running = false
        @Volatile var status = CarBluetoothMaintenanceStatus.NONE
        @Volatile var currentStep = CarBluetoothMaintenance.NO_STEP
        @Volatile var detail: String? = null

        override fun applies(context: Context): Boolean = true

        override fun ready(context: Context): Boolean = true

        override fun connectedPhones(context: Context): List<CarBluetoothPhone> = emptyList()

        override fun note(context: Context): String? = null

        override fun status(context: Context): String? = null

        override fun busy(context: Context): Boolean = running

        override fun operationRunning(context: Context): Boolean = running

        override fun idleAfterSession(context: Context) = Unit

        @Volatile var lastActionId: String? = null

        override fun performMaintenance(context: Context, id: String): String {
            lastActionId = id
            return ""
        }

        override fun maintenance(context: Context): CarBluetoothMaintenance = CarBluetoothMaintenance(
            title = "Head unit firmware",
            state = "This app's patched firmware is in place · SPP listening",
            detail = detail,
            actions = ACTIONS,
            steps = STEPS,
            currentStep = currentStep,
            status = status,
        )
    }

    private companion object {
        /**
         * The hop's own nine, as a build with it mounted draws them.
         *
         * Literal rather than taken from the hop, which this module cannot see: the point of them here
         * is to be lines the page can be asked about, and a test that read them off the thing under
         * test would agree with whatever it drew.
         */
        val STEPS = listOf(
            "Checking the installed firmware",
            "Preparing a rollback copy",
            "Mounting /system read-write",
            "Backing up the head unit's own firmware",
            "Stopping the gocsdk service",
            "Writing the patched firmware",
            "Checking what was written",
            "Mounting /system read-only again",
            "Starting the gocsdk service",
        )

        /**
         * The hop's three actions, with the one that writes `/system` marked as such.
         *
         * Literal for the same reason [STEPS] is. What is under test is which of them the page offers
         * in a given package, so they have to be fixed here rather than read off the page.
         */
        val ACTIONS = listOf(
            CarBluetoothMaintenance.Action(
                id = "payload",
                label = "Use the new payload",
                confirmation = "This restarts only the process this app put in place.",
                primary = true,
            ),
            CarBluetoothMaintenance.Action(
                id = "install",
                label = "Install the patched firmware",
                confirmation = "This replaces /system/bin/gocsdk on the head unit.",
                permanent = true,
            ),
            CarBluetoothMaintenance.Action(
                id = "restore",
                label = "Put the head unit's own firmware back",
                confirmation = "This puts the copy taken before the first install back.",
            ),
        )
    }
}
