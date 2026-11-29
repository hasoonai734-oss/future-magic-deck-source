package com.droiddeck.launcher.session

import com.droiddeck.launcher.session.Onboarding.Facts
import com.droiddeck.launcher.session.Onboarding.Step
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Test 16: "Getting ready · 50%" that never moved. */
class OnboardingStallTest {
    private var now = 1_000L
    private var cancels = 0

    @Before fun fresh() {
        Onboarding.resetProgress()
        Onboarding.active.value = emptyMap()
        Onboarding.failed.value = emptyMap()
        Onboarding.facts.value = Facts(runtime = true, proton = false, steam = false)
        Onboarding.clock = { now }
        Onboarding.cancelSteamPrefetch = { cancels++ }
    }

    @After fun restore() {
        Onboarding.active.value = emptyMap()
        Onboarding.failed.value = emptyMap()
        Onboarding.facts.value = Facts()
        Onboarding.clock = { android.os.SystemClock.elapsedRealtime() }
        Onboarding.cancelSteamPrefetch = { SteamClientPrefetch.cancel() }
    }

    private fun overall() = Onboarding.overall(Onboarding.rows(Onboarding.active.value, Onboarding.failed.value, Onboarding.facts.value))

    @Test fun staleCompatLayerProgressWasExactlyFiftyPercentForever() {
        Onboarding.report(Step.PROTON, "Installing", 100)
        Onboarding.facts.value = Facts(runtime = true, proton = true, steam = false)
        assertEquals(50, overall())
        assertTrue(Onboarding.settling())
    }

    @Test fun recheckDropsAFinishedStepThatNothingIsInstalling() {
        Onboarding.report(Step.PROTON, "Installing", 100)
        Onboarding.facts.value = Facts(runtime = true, proton = true, steam = false)
        Onboarding.dropFinished(protonBusy = false)
        assertFalse(Step.PROTON in Onboarding.active.value)
        assertFalse(Onboarding.settling())
    }

    @Test fun aStepStillInstallingKeepsItsProgress() {
        Onboarding.report(Step.PROTON, "Installing", 40)
        Onboarding.facts.value = Facts(runtime = true, proton = true, steam = false)
        Onboarding.dropFinished(protonBusy = true)
        assertTrue(Step.PROTON in Onboarding.active.value)
        Onboarding.facts.value = Facts(runtime = true, proton = false, steam = false)
        Onboarding.dropFinished(protonBusy = false)
        assertTrue("not ready yet: keep it", Step.PROTON in Onboarding.active.value)
    }

    @Test fun noProgressForThreeMinutesIsStalledAndNewProgressClearsIt() {
        Onboarding.report(Step.STEAM, "Downloading", -1)
        now += Onboarding.STALL_MS - 1
        assertNull(Onboarding.stalled())
        now += 1
        assertEquals(Step.STEAM, Onboarding.stalled())
        Onboarding.report(Step.STEAM, "Downloading", -1)
        assertEquals("the same report is not progress", Step.STEAM, Onboarding.stalled())
        Onboarding.report(Step.STEAM, "Downloading, 12 of 300 MB", 4)
        assertNull(Onboarding.stalled())
    }

    @Test fun aStuckSteamPrefetchIsGivenUpSoTheHomeScreenNeverWaitsForever() {
        Onboarding.facts.value = Facts(runtime = true, proton = true, steam = false)
        Onboarding.report(Step.STEAM, "Downloading", -1)
        assertEquals(50, overall())
        now += Onboarding.GIVE_UP_MS - 1
        assertFalse(Onboarding.giveUpStuckSteam())
        now += 1
        assertTrue(Onboarding.giveUpStuckSteam())
        assertEquals(1, cancels)
        assertFalse(Onboarding.settling())
        assertFalse(Onboarding.giveUpStuckSteam())
    }

    @Test fun theButtonNamesTheFirstActiveStep() {
        Onboarding.report(Step.STEAM, "Steam", 10)
        Onboarding.report(Step.PROTON, "Layers", 10)
        assertEquals(Step.PROTON, Onboarding.currentStep())
        assertEquals("Layers", Onboarding.currentLabel())
        assertEquals(com.droiddeck.launcher.R.string.onboarding_step_steam, Onboarding.stepName(Step.STEAM))
    }

    @Test fun finishAndFailForgetTheStallClock() {
        Onboarding.report(Step.RUNTIME, "x", 1)
        now += Onboarding.STALL_MS
        Onboarding.fail(Step.RUNTIME, "no")
        assertNull(Onboarding.stalled())
        assertEquals(0L, Onboarding.stalledFor(Step.RUNTIME))
    }
}
